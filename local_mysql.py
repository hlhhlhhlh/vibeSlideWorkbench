"""Manage a private loopback MySQL instance. No Windows service changes."""
import argparse
import json
import os
from pathlib import Path
import secrets
import subprocess
import sys
import time

ROOT = Path(__file__).resolve().parent
HOME = ROOT / "data/mysql-local"
BIN = Path(os.getenv("MYSQL_BIN", ROOT.parents[1] / "MySQL/bin"))
PORT = 13317
ACCOUNT = HOME / "credentials.json"
READY = HOME / "ready"
SQL = HOME / "bootstrap.sql"


def mysql(password, statement=None, source=None):
    command = [str(BIN / "mysql.exe"), "--no-defaults", "--host=127.0.0.1", f"--port={PORT}",
               "--user=root", "--default-character-set=utf8mb4", "--batch", "--skip-column-names"]
    if statement:
        command.extend(["-e", statement])
    return subprocess.run(command, stdin=source, capture_output=True, env=dict(os.environ, MYSQL_PWD=password))


def check(result):
    if result.returncode:
        raise SystemExit(result.stderr.decode("utf8", "replace"))
    return result.stdout.decode("utf8").strip()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=["init", "start", "stop", "status", "app", "cloud"])
    args = parser.parse_args()
    os.chdir(ROOT)
    folder = HOME / "db"
    server = [str(BIN / "mysqld.exe"), "--no-defaults", "--standalone", f"--datadir={folder}"]
    if args.command == "init":
        HOME.mkdir(parents=True, exist_ok=False)
        migration = HOME / "import.sql"
        cmd = [sys.executable, "migrate_mysql.py", str(migration)]
        if Path("data/slidebranch.db").exists():
            cmd.extend(["--workspace", "data"])
        if Path("cloud-data/accounts.db").exists():
            cmd.extend(["--cloud", "cloud-data"])
        subprocess.run(cmd, check=True)
        creds = {name: secrets.token_hex(32) for name in ("root", "app")}
        ACCOUNT.write_text(json.dumps(creds), encoding="ascii")
        SQL.write_text("ALTER USER 'root'@'localhost' IDENTIFIED BY '" + creds["root"] + "';\n"
                       "CREATE DATABASE slidebranch CHARACTER SET utf8mb4;\n"
                       "CREATE USER 'slidebranch'@'127.0.0.1' IDENTIFIED BY '" + creds["app"] + "';\n"
                       "GRANT SELECT,INSERT,UPDATE,DELETE,EXECUTE ON slidebranch.* TO 'slidebranch'@'127.0.0.1';\n",
                       encoding="ascii")
        subprocess.run(server + ["--initialize-insecure", "--console"], check=True)
    creds = json.loads(ACCOUNT.read_text(encoding="ascii"))
    if args.command in ("app", "cloud") and mysql(creds["root"], "SELECT 1").returncode:
        subprocess.run([sys.executable, str(Path(__file__).resolve()), "start"], check=True)
    if args.command in ("start", "init"):
        if args.command == "start" and not READY.exists():
            raise SystemExit("Incomplete initialization. Inspect data/mysql-local/db/server.err")
        if args.command == "init":
            server.append(f"--init-file={SQL}")
        if mysql(creds["root"], "SELECT 1").returncode:
            process = subprocess.Popen(server + ["--no-monitor", "--log-error=server.err", "--mysqlx=OFF",
                                       "--bind-address=127.0.0.1", f"--port={PORT}"],
                                       creationflags=subprocess.CREATE_NO_WINDOW,
                                       stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            for _ in range(45):
                if process.poll() is not None:
                    raise SystemExit("MySQL stopped. Check server.err and port 13317.")
                if not mysql(creds["root"], "SELECT 1").returncode:
                    break
                time.sleep(.4)
        if args.command == "init":
            check(mysql(creds["root"], "SELECT 1"))
            SQL.unlink()
            with migration.open("rb") as src:
                check(subprocess.run([str(BIN / "mysql.exe"), "--no-defaults", "--host=127.0.0.1",
                      f"--port={PORT}", "--user=root", "--default-character-set=utf8mb4", "slidebranch"],
                      stdin=src, capture_output=True, env=dict(os.environ, MYSQL_PWD=creds["root"])))
            migration.unlink()
            READY.touch()
    if args.command == "stop":
        check(mysql(creds["root"], "SHUTDOWN"))
        return
    print(check(mysql(creds["root"], "SELECT VERSION(),COUNT(*) AS projects FROM slidebranch.decks")))
    if args.command in ("app", "cloud"):
        java = Path(os.getenv("JAVA_HOME", "D:/java")) / "bin/java.exe"
        jar = "slidebranch-cloud" if args.command == "cloud" else "slidebranch"
        env = dict(os.environ, SLIDEBRANCH_MYSQL_USER="slidebranch", SLIDEBRANCH_MYSQL_PASSWORD=creds["app"],
                   SLIDEBRANCH_MYSQL_URL=f"jdbc:mysql://127.0.0.1:{PORT}/slidebranch")
        env["SLIDEBRANCH_DATA"] = str(ROOT / "data")
        env["SLIDEBRANCH_CLOUD_DATA"] = str(ROOT / "cloud-data")
        raise SystemExit(subprocess.call([str(java), "-jar", f"target/{jar}.jar"], env=env))


if __name__ == "__main__":
    main()
