"""Write a one-time import for a NEW database. Never modify source databases."""
import argparse
import re
import sqlite3
from pathlib import Path

resources = Path(__file__).resolve().parent / "src/main/resources"


def literal(value):
    if value is None:
        return "NULL"
    if isinstance(value, int):
        return str(value)
    return "CONVERT(X'" + value.encode("utf8").hex() + "' USING utf8mb4)"


def copy_tables(path, tables, output):
    db = sqlite3.connect(path.resolve().as_uri() + "?mode=ro", uri=True)
    try:
        db.execute("BEGIN")
        if db.execute("PRAGMA foreign_key_check").fetchone():
            raise ValueError("Broken foreign keys in " + str(path))
        if "slides" in tables:
            if db.execute("PRAGMA user_version").fetchone()[0] not in (13, 14):
                raise ValueError("Expected workbench schema v13 or v14")
            for sql in ["SELECT id FROM slides WHERE id NOT IN (SELECT id FROM slide_details)",
                        "SELECT id FROM generation_jobs WHERE retry_of_job_id>=id"]:
                if db.execute(sql).fetchone():
                    raise ValueError("Invalid history in " + str(path))
        for table in tables:
            rows = db.execute(f"SELECT * FROM {table}")
            columns = [c[0] for c in rows.description]
            if not all(re.fullmatch("[a-z_0-9]+", c) for c in columns):
                raise ValueError("Unexpected column")
            if table in ("images", "cloud_users"):
                columns.append("state")
            count = 0
            for row in rows:
                if table in ("images", "cloud_users"):
                    row += ("approved",)
                values = ",".join(map(literal, row))
                output.write(f"INSERT INTO {table} ({','.join(columns)}) VALUES ({values});\n")
                count += 1
            print(table, count)
    finally:
        db.close()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    parser.add_argument("--workspace", type=Path)
    parser.add_argument("--cloud", type=Path)
    args = parser.parse_args()
    local = (resources / "mysql.sql").read_text(encoding="utf8")
    cloud = (resources / "mysql-cloud.sql").read_text(encoding="utf8")
    with args.output.open("x", encoding="utf8") as out:
        out.write("SET NAMES utf8mb4;\nSET time_zone='+00:00';\n")
        tables, constraints = local.split("ALTER TABLE", 1)
        out.write(tables)
        if args.workspace:
            out.write("START TRANSACTION;\n")
            copy_tables(args.workspace / "slidebranch.db", re.findall(r"CREATE TABLE (\w+)", tables), out)
            out.write("COMMIT;\n")
        out.write("ALTER TABLE" + constraints)
        tables, routines = cloud.split("DELIMITER", 1)
        out.write(tables)
        if args.cloud:
            out.write("START TRANSACTION;\n")
            copy_tables(args.cloud / "accounts.db", ["cloud_users"], out)
            copy_tables(args.cloud / "gallery/gallery.db", ["images"], out)
            out.write("COMMIT;\n")
        out.write("DELIMITER" + routines)


if __name__ == "__main__":
    main()
