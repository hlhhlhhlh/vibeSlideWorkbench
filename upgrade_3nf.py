"""Offline upgrade of the managed Windows instance. Never overwrite an existing schema."""
from collections import Counter
from contextlib import ExitStack
import json
import os
from pathlib import Path
import re
import subprocess

from local_mysql import ACCOUNT, BIN, ENV, PORT, ROOT, SWITCH, check, mysql
from migrate_mysql import LOCAL, CLOUD, convert, mysql_data, render


def canonical(rows):
    def normalize(key, value):
        if key.endswith("_at") and isinstance(value, str) and "." in value:
            return value.rstrip("0").rstrip(".")
        return value
    return Counter(tuple(sorted((k, normalize(k, v)) for k, v in row.items() if v is not None))
                   for row in rows)


def install(schema, data, password):
    if not re.fullmatch("[a-z0-9_]+", schema):
        raise ValueError("Unexpected schema name")
    check(mysql(password, f"CREATE DATABASE {schema} CHARACTER SET utf8mb4"))
    check(subprocess.run([str(BIN / "mysql.exe"), "--no-defaults", "--host=127.0.0.1",
                          f"--port={PORT}", "-uroot", "--default-character-set=utf8mb4", schema],
                         input="".join(render(data)).encode(), capture_output=True,
                         env=dict(os.environ, MYSQL_PWD=password)))
    copied = mysql_data(schema, data)
    for table, rows in data.items():
        if canonical(rows) != canonical(copied[table]):
            raise ValueError(f"Copy differs in {table}")
    for table, view in [("slides","slide_details"), ("generation_jobs","generation_job_details"),
                        ("image_nodes","image_node_details"), ("event_log","project_activity_details")]:
        count = check(mysql(password, f"SELECT COUNT(*) FROM {schema}.{view}"))
        expected = sum(r.get("target_id") is None for r in data[table])
        if int(count) != expected:
            raise ValueError(f"Unexpected row count in {view}")


def main():
    import msvcrt
    if ENV.get("SLIDEBRANCH_MYSQL_URL") or SWITCH.exists():
        raise SystemExit("Expected the original managed database.")
    os.chdir(ROOT)
    with ExitStack() as locks:
        for key, folder in [("SLIDEBRANCH_DATA","data"), ("SLIDEBRANCH_CLOUD_DATA","cloud-data")]:
            directory = Path(ENV.get(key) or folder)
            directory.mkdir(parents=True, exist_ok=True)
            handle = locks.enter_context((directory / "instance.lock").open("a+b"))
            handle.seek(0)
            msvcrt.locking(handle.fileno(), msvcrt.LK_NBLCK, 1)
        password = json.loads(ACCOUNT.read_text())["root"]
        source = mysql_data("slidebranch", LOCAL + CLOUD)
        data = convert(source)
        install("slidebranch3nf", data, password)
        current = mysql_data("slidebranch", LOCAL + CLOUD)
        if any(canonical(source[t]) != canonical(current[t]) for t in source):
            raise SystemExit("Source changed during migration. No switch made.")
        check(mysql(password, "GRANT SELECT,INSERT,UPDATE,DELETE,EXECUTE ON slidebranch3nf.* "
                              "TO 'slidebranch'@'127.0.0.1'"))
        SWITCH.touch(exist_ok=False)
        print("Using slidebranch3nf. Original slidebranch retained.", {k:len(v) for k,v in data.items()})


if __name__ == "__main__":
    main()
