"""Run after mvn package. Two authenticated clients edit the same temporary project."""
from contextlib import closing
from http.server import ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlsplit
import sqlite3
import tempfile
import threading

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
        with closing(sqlite3.connect(data / "slidebranch.db")) as db, db:
            db.execute("UPDATE decks SET owner_id=(SELECT id FROM workbench_identities "
                       "WHERE name='alice@example.test') WHERE id=?", (deck,))
            db.execute("INSERT INTO deck_members(deck_id,user_id,permission) "
                       "SELECT ?,id,'editor' FROM workbench_identities WHERE name='bob@example.test'", (deck,))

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
        with closing(sqlite3.connect(data / "slidebranch.db")) as db:
            assert db.execute("SELECT COUNT(*) FROM slide_requirements WHERE slide_id=?", (slide,)).fetchone() == (2,)
            events = db.execute("SELECT action FROM project_activity WHERE slide_id=? ORDER BY id", (slide,))
            assert [row[0] for row in events] == [
                "PAGE_ADDED", "PAGE_RENAMED", "REQUIREMENTS_CHANGED", "IMAGE_ADOPTED", "IMAGE_UNADOPTED"
            ]
        bob.request(restore, {"edit_revision": edit + 4})
        restored = alice.request(project)["slides"][0]
        assert restored["title"] == "初稿" and restored["requirements_revision"] == rev + 2


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="concurrency-", dir=JAR.parent) as directory:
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
