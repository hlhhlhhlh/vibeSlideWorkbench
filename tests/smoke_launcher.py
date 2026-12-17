"""Start real workbench and cloud jars on disposable ports, without sending email."""
import json
import os
from pathlib import Path
import socket
import subprocess
import urllib.request
from unittest.mock import patch

from mysql_fixture import settings, test_directory
from local_mysql import ROOT, BIN, check
import launcher


def free_port():
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return str(s.getsockname()[1])


def main():
    with test_directory("services-", ROOT / "target") as folder:
        credentials = settings(folder)
        schema = credentials["SLIDEBRANCH_MYSQL_URL"].split("/")[-1]
        from local_mysql import PORT
        check(subprocess.run([str(BIN / "mysql.exe"), "--no-defaults", "--host=127.0.0.1",
                              f"--port={PORT}", "-uroot", schema],
                             input=(ROOT / "src/main/resources/mysql-cloud.sql").read_bytes(),
                             env=dict(os.environ, MYSQL_PWD=credentials["SLIDEBRANCH_MYSQL_PASSWORD"]),
                             capture_output=True))
        app, cloud = free_port(), free_port()
        while app == cloud:
            cloud = free_port()
        config = folder / "slidebranch.json"
        config.write_text(json.dumps(dict(SLIDEBRANCH_PORT=app, SLIDEBRANCH_CLOUD_PORT=cloud,
                                          SLIDEBRANCH_CLOUD_ADMIN_EMAIL="admin@example.org",
                                          SLIDEBRANCH_SMTP_PASSWORD="unused")))
        with patch.dict(os.environ, {k:v for k,v in os.environ.items() if not k.startswith("SLIDEBRANCH_")}, clear=True):
            env = launcher.configuration(config)
        env.update(credentials, SLIDEBRANCH_DATA=str(folder / "work"),
                   SLIDEBRANCH_CLOUD_DATA=str(folder / "cloud"))
        assert "SLIDEBRANCH_SMTP_PASSWORD" not in launcher.child_env("app", env)
        opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
        url = f"http://127.0.0.1:{app}"

        def read(path):
            with opener.open(url + path, timeout=10) as response:
                return response.read()

        wait = launcher.wait_ready
        services = {}

        def inspect(process, endpoint, role):
            services[role] = process
            wait(process, endpoint, role)
            if role == "app":
                assert json.loads(read("/api/services")) == dict(workbench="online",database="online",cloud="online")
                assert json.loads(read("/api/cloud/status"))["login_available"]
                assert b'id="admin-entry"' in read("/") and b'id="services-dialog"' in read("/")
                login = urllib.request.Request(url + "/api/cloud/login", b"{}",
                    {"X-SlideBranch":"1","Content-Type":"application/json"})
                with opener.open(login, timeout=5) as response:
                    auth = json.load(response)["url"]
                assert auth.startswith(f"http://127.0.0.1:{cloud}/authorize?")
                with opener.open(auth, timeout=5) as response:
                    assert b"/authorize/code" in response.read()
                services["cloud"].terminate()
                services["cloud"].wait(timeout=10)
                assert json.loads(read("/api/services"))["cloud"] == "offline"
                raise KeyboardInterrupt

        with patch.object(launcher,"wait_ready",inspect):
            launcher.launch(env,False)
        assert len(services) == 2 and all(p.poll() is not None for p in services.values())
        assert not launcher.prepare_cloud(dict(SLIDEBRANCH_CLOUD_URL="https://example.org"))
        print("Startup, real login page, service status, cloud disconnect and cleanup passed.")


if __name__ == "__main__":
    main()
