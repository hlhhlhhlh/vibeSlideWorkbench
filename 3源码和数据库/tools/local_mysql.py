"""Manage a private loopback MySQL instance. No Windows service changes."""
import argparse
import json
import os
from pathlib import Path
import secrets
import subprocess
import sys
import time
from launcher import configuration, mysql_bin, java_command, child_env, launch

ROOT = Path(__file__).resolve().parents[1]
HOME = ROOT / "data/mysql-local"
ENV = configuration()
BIN = mysql_bin(ENV) if not ENV.get("SLIDEBRANCH_MYSQL_URL") else None
PORT = int(ENV.get("MYSQL_PORT", "13317"))
ACCOUNT = HOME / "credentials.json"
SWITCH = HOME / "use-3nf"
SCHEMA = "slidebranch3nf" if SWITCH.exists() else "slidebranch"
READY = HOME / "ready"
SQL = HOME / "bootstrap.sql"


def mysql(password, statement=None, source=None):
    if not BIN:
        raise SystemExit("请在 slidebranch.json 中配置 MYSQL_BIN。")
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
    parser.add_argument("command", choices=["init", "start", "stop", "status", "app", "cloud", "up"])
    parser.add_argument("--no-browser", action="store_true")
    args = parser.parse_args()
    os.chdir(ROOT)
    if args.command in ("app", "cloud", "up"):
        env = ENV.copy()
        if env.get("SLIDEBRANCH_MYSQL_URL"):
            if not env["SLIDEBRANCH_MYSQL_URL"].startswith("jdbc:mysql://") or not all(
                    env.get(k) for k in ("SLIDEBRANCH_MYSQL_USER", "SLIDEBRANCH_MYSQL_PASSWORD")):
                raise SystemExit("外部数据库需要 MySQL JDBC 地址、用户名及密码。")
        else:
            if not READY.exists() and (HOME.exists() or args.command != "up"):
                raise SystemExit("本机数据库未就绪，请检查 data/mysql-local，首次使用请执行 init。")
            subprocess.run([sys.executable, "-X", "utf8", str(Path(__file__).resolve()),
                            "start" if READY.exists() else "init"], check=True)
            creds = json.loads(ACCOUNT.read_text(encoding="ascii"))
            env.update(SLIDEBRANCH_MYSQL_USER="slidebranch", SLIDEBRANCH_MYSQL_PASSWORD=creds["app"],
                       SLIDEBRANCH_MYSQL_URL=f"jdbc:mysql://127.0.0.1:{PORT}/{SCHEMA}")
        env.setdefault("SLIDEBRANCH_DATA", str(ROOT / "data"))
        env.setdefault("SLIDEBRANCH_CLOUD_DATA", str(ROOT / "cloud-data"))
        if args.command == "up":
            return launch(env, not args.no_browser)
        raise SystemExit(subprocess.call(java_command(args.command, env), env=child_env(args.command, env)))
    if ENV.get("SLIDEBRANCH_MYSQL_URL"):
        raise SystemExit("当前使用外部数据库。此命令仅管理本机独立实例。")
    if not BIN:
        raise SystemExit("未找到 MySQL，请在 slidebranch.json 中配置 MYSQL_BIN。")
    if args.command != "init" and not READY.exists():
        raise SystemExit("本机数据库尚未初始化或初始化中断，请检查 data/mysql-local。")
    print(f"MySQL  {BIN}  127.0.0.1:{PORT}", flush=True)
    folder = HOME / "db"
    server = [str(BIN / "mysqld.exe"), "--no-defaults", "--standalone", f"--datadir={folder}"]
    if args.command == "init":
        HOME.mkdir(parents=True, exist_ok=False)
        migration = HOME / "import.sql"
        cmd = [sys.executable, "-X", "utf8", str(ROOT / "tools/migrate_mysql.py"), str(migration)]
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
    if args.command in ("start", "init"):
        if args.command == "init":
            server.append(f"--init-file={SQL}")
        if mysql(creds["root"], "SELECT 1").returncode:
            process = subprocess.Popen(server + ["--no-monitor", "--log-error=server.err", "--mysqlx=OFF",
                                       "--bind-address=127.0.0.1", f"--port={PORT}"],
                                       creationflags=subprocess.CREATE_NO_WINDOW,
                                       stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            for _ in range(45):
                if process.poll() is not None:
                    raise SystemExit(f"MySQL stopped. Check server.err and port {PORT}.")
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
    print(check(mysql(creds["root"], f"SELECT VERSION(),'{SCHEMA}',COUNT(*) AS projects FROM {SCHEMA}.decks")))


if __name__ == "__main__":
    main()
