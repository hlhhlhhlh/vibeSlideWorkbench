"""Test real MySQL, two independent login flows and one LAN invitation, without SMTP."""
from html import unescape
from http.cookiejar import CookieJar
import ipaddress
import os
from pathlib import Path
import re
import socket
import subprocess
import time
from urllib.error import HTTPError
from urllib.parse import urlencode
from urllib.request import build_opener, HTTPCookieProcessor, ProxyHandler, Request

from mysql_fixture import Fixture, ROOT, settings, test_directory
from smoke_coursework import API, JAVA, JAR
from smoke_launcher import free_port


def login(port, origin, email, folder, pending=False):
    opener = build_opener(ProxyHandler({}), HTTPCookieProcessor(CookieJar()))
    api = API(port, opener)
    api.base = origin + "/api"
    assert api.request("/cloud/status")["lan_login_available"]
    url = api.request("/cloud/login", {})["url"]
    auth = url.split("/authorize?")[0]
    if "member" in email:
        assert auth == origin
    with opener.open(url, timeout=8) as r:
        flow = re.search(r'name="flow" value="([^"]+)"', r.read().decode())[1]

    def submit(step, **values):
        body = urlencode(dict(flow=flow, email=email, **values)).encode()
        with opener.open(Request(auth + "/authorize/" + step, body, {"Origin": auth}), timeout=8) as r:
            return r.read().decode()

    mail = folder / "mail"
    mail.unlink(missing_ok=True)
    assert "/authorize/verify" in submit("code")
    for _ in range(100):
        if mail.exists() and mail.stat().st_size == 6:
            break
        time.sleep(.05)
    if pending:
        try:
            submit("verify", code=mail.read_text())
        except HTTPError as error:
            assert error.code == 403 and "等待管理员审核" in error.read().decode()
            assert not api.request("/cloud/status").get("user")
            return
        raise AssertionError("New account was admitted without approval")
    page = submit("verify", code=mail.read_text())
    callback = unescape(re.search(r'class="return-link" href="([^"]+)"', page)[1])
    assert callback.startswith(origin + "/api/cloud/callback?")
    with opener.open(callback, timeout=8) as r:
        assert r.status == 200
    assert api.request("/cloud/status")["user"]["email"] == email
    return api


def smoke(folder):
    addresses = socket.gethostbyname_ex(socket.gethostname())[2]
    ip = next(a for a in addresses if any(ipaddress.ip_address(a) in ipaddress.ip_network(net)
              for net in ("192.168.0.0/16", "172.16.0.0/12", "10.0.0.0/8")))
    port, cloud = free_port(), free_port()
    while port == cloud:
        cloud = free_port()
    env = {k:v for k,v in os.environ.items() if not k.startswith(("SLIDEBRANCH_", "RIGHTAPI_", "IMAGE_"))}
    env.update(settings(folder), SLIDEBRANCH_HOTSPOT="1", SLIDEBRANCH_HOTSPOT_ADDRESS=ip,
               SLIDEBRANCH_PORT=port, SLIDEBRANCH_CLOUD_URL=f"http://127.0.0.1:{cloud}")
    Fixture(folder).execute("INSERT INTO principals(name,state,registered_at,linked) "
                            "VALUES('member@example.org','approved',NOW(),FALSE)")
    cp = os.pathsep.join(map(str, (folder, JAR, JAR.parent / "slidebranch-cloud.jar")))
    compiler = Path(JAVA).with_name("javac.exe" if os.name == "nt" else "javac")
    subprocess.run([compiler, "-cp", cp, "-d", folder, ROOT/"tests/HotspotHost.java",
                    ROOT/"tests/HotspotMail.java"], check=True)
    processes = []
    try:
        for args in [["studio.slidebranch.cloud.HotspotMail", cloud], ["studio.slidebranch.HotspotHost", port]]:
            process = subprocess.Popen([JAVA, "-cp", cp, *args], cwd=folder, stdin=subprocess.PIPE, env=env)
            processes.append(process)
            for _ in range(160):
                assert process.poll() is None
                with socket.socket() as probe:
                    probe.settimeout(.1)
                    if probe.connect_ex(("127.0.0.1", int(args[1]))) == 0:
                        break
                time.sleep(.05)
        owner = login(port, f"http://127.0.0.1:{port}", "owner@example.org", folder)
        deck = owner.request("/decks", {"title":"Shared"}, status=201)["id"]
        url = owner.request(f"/decks/{deck}/invitation", {"permission":"editor"}, status=201)["url"]
        origin, token = url.split("/#/invite/")
        assert origin == f"http://{ip}:{port}"
        guest = API(port)
        guest.base = origin + "/api"
        guest.request("/decks", status=401)
        guest.request("/cloud/admin", {}, status=401)
        login(port, origin, "new-user@another.example", folder, pending=True)
        assert Fixture(folder).execute("SELECT state FROM cloud_users WHERE email='new-user@another.example'").fetchone() == ("pending",)
        member = login(port, origin, "member@example.org", folder)
        assert member.request("/invitations/accept", {"token":token})["deck"] == deck
        assert member.request("/decks")["decks"][0]["id"] == deck
        slide = member.request(f"/decks/{deck}/slides", {}, status=201)["id"]
        assert owner.request(f"/decks/{deck}")["slides"][0]["id"] == slide
        print("Hotspot login, callback, invitation, shared edits and guest isolation passed.")
    finally:
        for process in reversed(processes):
            process.stdin.close()
            process.wait(timeout=20)


if __name__ == "__main__":
    with test_directory("hotspot-", ROOT/"target") as folder:
        smoke(folder)
