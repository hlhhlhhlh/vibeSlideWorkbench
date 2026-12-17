"""Convert a v13/v14 SQLite workspace or a 19-table MySQL database into a NEW schema."""
import argparse
from collections import defaultdict
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import sqlite3

DDL = Path(__file__).resolve().parent / "src/main/resources/mysql.sql"
LOCAL = """assets exports export_items library_items deck_version_slides workbench_identities
decks deck_members deck_versions project_activity slide_requirements slides generation_jobs
image_nodes library_item_tags""".split()
CLOUD = ["cloud_users", "images", "audit_log", "cloud_sessions"]


def literal(value):
    if value is None:
        return "NULL"
    if isinstance(value, int):
        return str(int(value))
    if isinstance(value, bytes):
        return "X'" + value.hex() + "'"
    return "CONVERT(X'" + value.encode("utf8").hex() + "' USING utf8mb4)"


def sqlite_data(path, tables):
    db = sqlite3.connect(path.resolve().as_uri() + "?mode=ro", uri=True)
    try:
        db.row_factory = sqlite3.Row
        db.execute("BEGIN")
        if db.execute("PRAGMA foreign_key_check").fetchone():
            raise ValueError("Broken foreign keys in " + str(path))
        if "slides" in tables and db.execute("PRAGMA user_version").fetchone()[0] not in (13, 14):
            raise ValueError("Expected workbench schema v13 or v14")
        return {table: [dict(r) for r in db.execute("SELECT * FROM " + table)] for table in tables}
    finally:
        db.close()


def mysql_data(schema, tables):
    """Read one consistent snapshot through the private local MySQL client."""
    from local_mysql import ACCOUNT, check, mysql
    if not re.fullmatch("[a-zA-Z0-9_]+", schema):
        raise ValueError("Invalid schema")
    password = json.loads(ACCOUNT.read_text())["root"]

    def read(sql):
        return [r for r in check(mysql(password, sql)).splitlines() if r.strip()]

    columns = defaultdict(list)
    for line in read(f"""SELECT c.table_name,c.column_name FROM information_schema.columns c
            JOIN information_schema.tables t USING(table_schema,table_name)
            WHERE c.table_schema='{schema}' AND t.table_type='BASE TABLE'
            ORDER BY c.table_name,c.ordinal_position"""):
        table, field = line.split("\t")
        if not re.fullmatch("[a-z_0-9]+", field):
            raise ValueError("Unexpected column")
        columns[table].append(field)
    if set(columns) != set(tables):
        raise ValueError(f"Unexpected schema for {schema}: {sorted(columns)}")
    queries = ["USE " + schema, "SET time_zone='+00:00'", "START TRANSACTION WITH CONSISTENT SNAPSHOT, READ ONLY"]
    for table, fields in columns.items():
        expr = ",".join("HEX(token_hash)" if f == "token_hash" else f"\x60{f}\x60" for f in fields)
        queries.append(f"SELECT '{table}',HEX(JSON_ARRAY({expr})) FROM {table}")
    queries.append("COMMIT")
    data = {k: [] for k in columns}
    for line in read(";\n".join(queries)):
        table, payload = line.split("\t")
        row = dict(zip(columns[table], json.loads(bytes.fromhex(payload))))
        if "token_hash" in row:
            row["token_hash"] = bytes.fromhex(row["token_hash"])
        data[table].append(row)
    return data


def convert(source):
    data = {t: [dict(row) for row in source.get(t, [])] for t in LOCAL + CLOUD}
    now = datetime.now(timezone.utc).strftime("%Y-%m-%d %H:%M:%S")
    revisions = {(r["slide_id"],r["revision"]) for r in data["slide_requirements"]}
    if any((p["id"],p["requirements_revision"]) not in revisions for p in data["slides"]):
        raise ValueError("Missing current requirements")
    if any((j["retry_of_job_id"] or 0) >= j["id"] for j in data["generation_jobs"]):
        raise ValueError("Invalid retry chain")

    # Preserve public user/image IDs, disk export filenames and audit targets.
    users = {}
    principals = []
    for u in data.pop("cloud_users"):
        row = dict(id=u["id"], name=u["email"].lower(), kind="cloud", linked=0,
                   state=u.get("state","approved"), registered_at=u.get("created_at") or now)
        users[row["name"]] = row
        principals.append(row)
    offset = max((row["id"] for row in principals), default=0)
    mapping = {None: None}
    for w in data.pop("workbench_identities"):
        match = users.get(w["name"].lower()) if w["kind"] == "cloud" else None
        if match is None:
            match = dict(w, id=w["id"]+offset, linked=1, state=None, registered_at=None)
            principals.append(match)
        match["linked"] = 1
        mapping[w["id"]] = match["id"]
    data["principals"] = principals
    for table, column in [("decks","owner_id"),("deck_members","user_id"),
                          ("deck_versions","created_by"),("project_activity","actor_id")]:
        for row in data[table]:
            row[column] = mapping[row[column]]

    snapshots = data.pop("exports")
    offset = max((row["id"] for row in snapshots), default=0)
    for v in data.pop("deck_versions"):
        snapshots.append(dict(v, id=v["id"]+offset))
    for row in data["deck_version_slides"] + data["project_activity"]:
        if row["version_id"] is not None:
            row["version_id"] += offset
    data["snapshots"] = snapshots

    events = data.pop("project_activity")
    offset = max((row["id"] for row in events), default=0)
    max_target = 0
    for a in data.pop("audit_log"):
        if a["event_type"] in ("upload","image_approved","image_rejected"):
            max_target = max(max_target, a["target_id"])
        events.append(dict(id=a["id"]+offset, actor_id=a["actor_id"], action=a["event_type"],
                           target_id=a["target_id"], created_at=a["happened_at"]))
    data["event_log"] = events

    materials = data.pop("images")
    tags = []
    for image in materials:
        image.setdefault("state","approved")
        image["created_at"] = image["created_at"].replace("T"," ").rstrip("Z")
        labels = image.pop("tags_json")
        if isinstance(labels, str):
            labels = json.loads(labels)
        if not isinstance(labels,list) or any(not isinstance(t,str) for t in labels):
            raise ValueError("Malformed image tags")
        for n, tag in enumerate(labels,1):
            tags.append(dict(material_id=image["id"], position=n, tag=tag))
    offset = max([max_target] + [row["id"] for row in materials])
    for row in data.pop("library_items"):
        materials.append(dict(row,id=row["id"]+offset))
    for row in data.pop("library_item_tags"):
        row["material_id"] = row.pop("library_item_id")+offset
        tags.append(row)
    for node in data["image_nodes"]:
        if node["library_item_id"] is not None:
            node["library_item_id"] += offset
    data["materials"], data["material_tags"] = materials, tags
    return data


def render(data):
    tables, constraints = DDL.read_text(encoding="utf8").split("ALTER TABLE",1)
    names = re.findall(r"CREATE TABLE (\w+)", tables)
    if set(names) != set(data):
        raise ValueError("Unexpected table set")
    yield "SET NAMES utf8mb4;\nSET time_zone='+00:00';\n"
    yield tables
    yield "START TRANSACTION;\n"
    for table in names:
        for row in data[table]:
            if not all(re.fullmatch("[a-z_0-9]+", c) for c in row):
                raise ValueError("Unexpected column")
            values = ",".join(map(literal, row.values()))
            yield f"INSERT INTO {table} ({','.join(row)}) VALUES ({values});\n"
    yield "COMMIT;\nALTER TABLE" + constraints


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    parser.add_argument("--workspace", type=Path)
    parser.add_argument("--cloud", type=Path)
    parser.add_argument("--mysql-source")
    args = parser.parse_args()
    if args.mysql_source and (args.workspace or args.cloud):
        parser.error("Use a single source system")
    source = mysql_data(args.mysql_source, LOCAL+CLOUD) if args.mysql_source else {}
    if args.workspace:
        source.update(sqlite_data(args.workspace/"slidebranch.db", LOCAL))
    if args.cloud:
        source.update(sqlite_data(args.cloud/"accounts.db", ["cloud_users"]))
        source.update(sqlite_data(args.cloud/"gallery/gallery.db", ["images"]))
    data = convert(source)
    with args.output.open("x", encoding="utf8") as out:
        out.writelines(render(data))
    print({k:len(v) for k,v in data.items()})


if __name__ == "__main__":
    main()
