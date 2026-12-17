"""Run after mvn package. Two authenticated clients edit the same temporary project."""
from http.server import ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlsplit
from mysql_fixture import Fixture, settings as mysql_settings
from mysql_fixture import test_directory
import threading
import hashlib
import secrets

from smoke_cloud_session import CloudFixture, sign_in
from smoke_coursework import JAR, single_pixel_png, workbench


def smoke(root, cloud):
    data = root / "workspace"
    with workbench(root, data, SLIDEBRANCH_CLOUD_URL=f"http://127.0.0.1:{cloud.server_port}") as local:
        port = urlsplit(local.base).port
        alice = sign_in(port, cloud, "alice@example.test")
        bob = sign_in(port, cloud, "bob@example.test")
        deck = alice.request("/decks", {"title": "编辑冲突测试"}, status=201)["id"]
        project = f"/decks/{deck}"
        slide = alice.request(project + "/slides", {"title": "初稿"}, status=201)["id"]
        page = f"/slides/{slide}"
        node = alice.request(page + "/upload", single_pixel_png(), status=201)["id"]
        db = Fixture(data)
        db.execute("UPDATE decks SET owner_id=(SELECT id FROM workbench_identities "
                   "WHERE name='alice@example.test') WHERE id=?", (deck,))
        # Seed a live link without opening a LAN listener. All joins use the real HTTP endpoint.
        def invite(permission):
            token = secrets.token_urlsafe(32)
            digest = hashlib.sha256(token.encode()).hexdigest()
            db.execute("UPDATE decks SET invite_token_hash=?,invite_permission=?,invite_expires_at=UNIX_TIMESTAMP()+300 "
                       "WHERE id=?", (digest, permission, deck))
            return {"token": token}

        accept = "/invitations/accept"
        for role, expected in [("viewer", "viewer"), ("editor", "editor"), ("viewer", "editor")]:
            link = invite(role)
            for _ in range(2):
                assert bob.request(accept, link)["deck"] == deck
            assert bob.request(project)["access"] == expected
        assert alice.request(accept, link)["deck"] == deck
        assert len(alice.request(project + "/members")["members"]) == 1
        alice.request(project + "/members", {"email":"bob@example.test", "permission":"viewer"})
        bob.request(accept, link, status=404)
        assert bob.request(project)["access"] == "viewer"
        alice.request(project + "/members", {"email":"bob@example.test", "permission":"editor"})

        initial = alice.request(project)["slides"][0]
        assert bob.request(project)["slides"][0] == initial
        version = alice.request(project + "/versions", {"name": "旧稿"}, status=201)["id"]
        restore = f"{project}/versions/{version}/pages/{slide}/restore"
        edit = initial["edit_revision"]
        rev = initial["requirements_revision"]
        fields = dict(page_type="内容", required_text="", content="80 座", local_style="")
        # Shared writes cannot bypass conflict detection by omitting the version.
        bob.request(page + "/rename", {"title": "未读取"}, status=400)
        bob.request(page + "/select", {"node": node}, status=400)
        bob.request(page + "/requirements", fields, status=400)
        alice.request(page + "/rename", {"title": "会场", "edit_revision": edit})
        bob.request(page + "/rename", {"title": "过期", "edit_revision": edit}, status=409)
        bob.request(page + "/select", {"node": node, "edit_revision": edit}, status=409)

        # Renaming does not invalidate a text edit. A second save of identical text is a no-op.
        saved = bob.request(page + "/requirements", dict(fields, revision=rev), status=201)
        assert saved["revision"] == rev + 1
        bob.request(page + "/requirements", dict(fields, revision=rev + 1), status=201)
        alice.request(page + "/requirements", dict(fields, revision=rev, content="60 座"), status=409)
        updated = alice.request(project)["slides"][0]
        assert (updated["title"], updated["content"], updated["edit_revision"]) == ("会场", "80 座", edit + 2)
        alice.request(page + "/select", {"node": node, "edit_revision": edit + 2})
        bob.request(page + "/select", {"node": None, "edit_revision": edit + 2}, status=409)
        bob.request(restore, {"edit_revision": edit + 2}, status=409)
        assert bob.request(project)["slides"][0]["selected_node_id"] == node
        bob.request(page + "/select", {"node": None, "edit_revision": edit + 3})
        db = Fixture(data)
        assert db.execute("SELECT COUNT(*) FROM slide_requirements WHERE slide_id=?", (slide,)).fetchone() == (2,)
        events = db.execute("SELECT action FROM project_activity WHERE slide_id=? ORDER BY id", (slide,))
        assert [row[0] for row in events] == [
            "PAGE_ADDED", "PAGE_RENAMED", "REQUIREMENTS_CHANGED", "IMAGE_ADOPTED", "IMAGE_UNADOPTED"
        ]
        bob.request(restore, {"edit_revision": edit + 4})
        restored = alice.request(project)["slides"][0]
        assert restored["title"] == "初稿" and restored["requirements_revision"] == rev + 2


if __name__ == "__main__":
    with test_directory(prefix="concurrency-", dir=JAR.parent) as directory:
        with ThreadingHTTPServer(("127.0.0.1", 0), CloudFixture) as cloud:
            cloud.tickets, cloud.users = {}, {}
            cloud.disabled = cloud.unavailable = None
            worker = threading.Thread(target=cloud.serve_forever, daemon=True)
            worker.start()
            try:
                smoke(Path(directory), cloud)
            finally:
                cloud.shutdown()
                worker.join()
    print("Two-client text, rename, selection, restore and conflict rollback passed.")
