"""Separate throwaway MySQL schema per test workspace, using the local developer instance."""
import atexit
import json
import os
from pathlib import Path
from contextlib import contextmanager
import shutil
import secrets
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from local_mysql import ACCOUNT, PORT, ROOT, mysql, check
from migrate_mysql import literal

schemas = {}


def settings(data, cloud=False):
    creds = json.loads(ACCOUNT.read_text())
    if data not in schemas:
        name = "sb_test_" + secrets.token_hex(10)
        check(mysql(creds["root"], f"CREATE DATABASE {name}"))
        atexit.register(mysql, creds["root"], f"DROP DATABASE {name}")
        with (ROOT / "src/main/resources" / ("mysql-cloud.sql" if cloud else "mysql.sql")).open("rb") as f:
            ddl = f.read()
        import subprocess
        from local_mysql import BIN
        check(subprocess.run([str(BIN / "mysql.exe"), "--no-defaults", "--host=127.0.0.1",
                              f"--port={PORT}", "-uroot", name], input=ddl,
                             env=dict(os.environ, MYSQL_PWD=creds["root"]), capture_output=True))
        schemas[data] = name
    return dict(SLIDEBRANCH_MYSQL_URL=f"jdbc:mysql://127.0.0.1:{PORT}/{schemas[data]}",
                SLIDEBRANCH_MYSQL_USER="root", SLIDEBRANCH_MYSQL_PASSWORD=creds["root"])


class Rows(list):
    def fetchone(self):
        return self[0] if self else None

    def fetchall(self):
        return list(self)


class Fixture:
    def __init__(self, data):
        self.name = schemas[data]
        self.password = json.loads(ACCOUNT.read_text())["root"]

    def execute(self, sql, args=()):
        parts = sql.split("?")
        assert len(parts) == len(args) + 1
        query = parts[0] + "".join(literal(a) + p for a, p in zip(args, parts[1:]))
        result = mysql(self.password, f"USE {self.name}; {query}; SELECT LAST_INSERT_ID()")
        if result.returncode:
            raise ValueError(result.stderr.decode("utf8","replace"))
        lines = result.stdout.decode().splitlines()
        rows = Rows(tuple(int(x) if x.isdigit() else x for x in line.split("\t")) for line in lines[:-1])
        rows.lastrowid = int(lines[-1])
        return rows

@contextmanager
def test_directory(prefix, dir):
    folder = Path(dir) / (prefix + secrets.token_hex(10))
    folder.mkdir()
    try:
        yield folder
    except Exception:
        print("Test files retained:", folder)
        raise
    else:
        shutil.rmtree(folder)
