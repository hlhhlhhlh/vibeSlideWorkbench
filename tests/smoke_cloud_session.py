"""Exercise workbench login and revocation with a loopback cloud fixture."""
from contextlib import closing
from hashlib import sha256
from http.cookiejar import CookieJar
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, urlencode, urlsplit
from urllib.request import HTTPCookieProcessor, ProxyHandler, build_opener
import base64
import json
import secrets
import sqlite3
import tempfile
import threading
import time

from smoke_coursework import API, JAR, single_pixel_png, workbench


class CloudFixture(BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def send_json(self, status, body):
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.end_headers()
        self.wfile.write(json.dumps(body).encode())

    def do_POST(self):
        if self.path == "/api/oauth/token":
            request = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
            user, challenge, redirect = self.server.tickets.pop(request["code"])
            verifier = sha256(request["code_verifier"].encode()).digest()
            assert base64.urlsafe_b64encode(verifier).decode().rstrip("=") == challenge
            assert request["redirect_uri"] == redirect
            token = secrets.token_urlsafe(32)
            self.server.users[token] = user
            self.send_json(200, {"user": user, "access_token": token, "expires_in": 300})
        elif self.path == "/api/oauth/revoke":
            self.send_json(503, {"error": "Offline in this fixture"})
        else:
            self.send_json(404, {"error": "Unsupported fixture route"})

    def do_GET(self):
        assert self.path == "/api/session"
        user = self.server.users.get(self.headers.get("Authorization", "").removeprefix("Bearer "))
        if user is None or user["email"] == self.server.disabled:
            self.send_json(401, {"error": "Session rejected"})
        elif user["email"] == self.server.unavailable:
            self.send_json(503, {"error": "Offline in this fixture"})
        else:
            self.send_json(200, {"user": user})


def sign_in(port, cloud, email):
    api = API(port, build_opener(ProxyHandler({}), HTTPCookieProcessor(CookieJar())))
    api.request("/cloud/connected", status=401)
    query = parse_qs(urlsplit(api.request("/cloud/login", {})["url"]).query)
    code = secrets.token_urlsafe(32)
    user = {"id": len(cloud.users) + 1, "email": email, "admin": False}
    cloud.tickets[code] = (user, query["code_challenge"][0], query["redirect_uri"][0])
    api.request("/cloud/callback?" + urlencode({"state": "invalid", "code": code}), status=400)
    result = api.request("/cloud/callback?" + urlencode({"state": query["state"][0], "code": code}), binary=True)
    assert "云端登录成功".encode() in result
    assert api.request("/cloud/status")["user"]["email"] == email
    return api


def smoke(root, cloud):
    data = root / "workspace"
    with workbench(root, data, SLIDEBRANCH_CLOUD_URL=f"http://127.0.0.1:{cloud.server_port}") as anonymous:
        port = urlsplit(anonymous.base).port
        owner_email, editor_email = "owner@example.test", "editor@example.test"
        owner = sign_in(port, cloud, owner_email)
        editor = sign_in(port, cloud, editor_email)
        local = anonymous.request("/decks", {"title": "本地项目"}, status=201)["id"]
        deck = owner.request("/decks", {"title": "协作项目"}, status=201)["id"]
        slide = owner.request(f"/decks/{deck}/slides", {}, status=201)["id"]
        node = owner.request(f"/slides/{slide}/upload", single_pixel_png(), status=201)["id"]
        with closing(sqlite3.connect(data / "slidebranch.db")) as db, db:
            db.execute("UPDATE decks SET owner_id=(SELECT id FROM workbench_identities WHERE name=? AND kind='cloud') WHERE id=?",
                       (owner_email, deck))
            db.execute("INSERT INTO deck_members(deck_id,user_id,permission) "
                       "SELECT ?,id,'editor' FROM workbench_identities WHERE name=? AND kind='cloud'", (deck, editor_email))
        assert editor.request(f"/decks/{deck}")["access"] == "editor"
        editor.request(f"/cloud/nodes/{node}/share", {"name": "测试"}, status=403)
        assert owner.request(f"/decks/{deck}")["access"] == "owner"

        cloud.disabled = editor_email
        cloud.unavailable = owner_email
        time.sleep(31)
        assert editor.request("/cloud/status")["user"] is None
        editor.request(f"/decks/{deck}", status=401)
        editor.request("/cloud/connected", status=401)
        owner.request("/cloud/status", status=503)
        owner.request(f"/decks/{deck}", status=401)
        assert owner.request(f"/decks/{local}")["deck"]["title"] == "本地项目"
        assert owner.request("/cloud/logout", {}) == {"ok": True, "cloud_revoked": False}
        assert owner.request("/cloud/status")["user"] is None


if __name__ == "__main__":
    assert JAR.is_file(), "Build the application with mvn package first."
    with tempfile.TemporaryDirectory(prefix="cloud-smoke-", dir=JAR.parent) as directory:
        with ThreadingHTTPServer(("127.0.0.1", 0), CloudFixture) as cloud:
            cloud.tickets, cloud.users = {}, {}
            cloud.disabled = cloud.unavailable = None
            thread = threading.Thread(target=cloud.serve_forever, daemon=True)
            thread.start()
            try:
                smoke(Path(directory), cloud)
            finally:
                cloud.shutdown()
                thread.join()
    print("Login callback, public-share permission, cloud revocation and local logout passed.")
