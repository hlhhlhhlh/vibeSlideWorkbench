"""Run after mvn package: python tests/smoke_queue.py."""
from contextlib import closing
from pathlib import Path
import sqlite3
import tempfile
import time

from smoke_coursework import JAR, workbench


QUEUES = {
    "generation_jobs": ("queued_jobs", """
        INSERT INTO generation_jobs(requirements_id, instruction, provider, model, status)
        VALUES(1, 'cover', 'demo', 'local-preview', ?)
    """),
    "exports": ("queued_exports", "INSERT INTO exports(deck_id, format, status) VALUES(1, 'pdf', ?)"),
}


def rejected(db, sql, *args):
    try:
        db.execute(sql, args)
    except sqlite3.IntegrityError as error:
        assert error.sqlite_errorname == "SQLITE_CONSTRAINT_TRIGGER", error
        return
    raise AssertionError((sql, args))


def check_queue(db, table, index, insert):
    poll = f"SELECT * FROM {table} WHERE status='queued' ORDER BY id LIMIT 1"
    plan = list(db.execute("EXPLAIN QUERY PLAN " + poll))
    assert any(index in row[3] for row in plan), plan
    assert db.execute(poll).fetchone() is None
    for status in ("running", "succeeded", "failed"):
        rejected(db, insert, status)

    first = db.execute(insert, ("queued",)).lastrowid
    second = db.execute(insert, ("queued",)).lastrowid
    assert db.execute(poll).fetchone()[0] == first
    update = f"UPDATE {table} SET status=? WHERE id=?"
    for status in ("succeeded", "failed"):
        rejected(db, update, status, first)
    db.execute(update, ("running", first))
    assert db.execute(poll).fetchone()[0] == second
    rejected(db, update, "queued", first)
    if table == "generation_jobs":
        rejected(db, update, "succeeded", first)  # No result yet.
        db.execute("INSERT INTO image_nodes(own_asset_id,job_id) VALUES(1,?)", (first,))
    db.execute(update, ("succeeded", first))
    db.execute(update, ("running", second))
    db.execute(update, ("failed", second))
    assert db.execute(poll).fetchone() is None
    for task, terminal in ((first, "succeeded"), (second, "failed")):
        for status in ("queued", "running", "succeeded", "failed"):
            if status != terminal:
                rejected(db, update, status, task)


def smoke(root):
    data = root / "workspace"
    file = data / "slidebranch.db"
    with workbench(root, data) as api:
        api.request("/decks/import", {"title": "Migration", "slides": [{"title": "Cover"}]}, status=201)
    with closing(sqlite3.connect(file)) as db, db:
        assert db.execute("PRAGMA user_version").fetchone() == (14,)
        # Recreate v13 by removing exactly the six objects added in v14.
        db.execute("PRAGMA foreign_keys=ON")
        for table, (index, insert) in QUEUES.items():
            db.execute(f"DROP INDEX {index}")
            db.execute(f"DROP TRIGGER {table}_initial_status")
            db.execute(f"DROP TRIGGER {table}_transition")
            db.execute(insert, ("failed",))
            db.execute(insert, ("running",))
        db.execute("PRAGMA user_version=13")
    with workbench(root, data):
        pass
    with closing(sqlite3.connect(file)) as db, db:
        assert db.execute("PRAGMA user_version").fetchone() == (14,)
        db.execute("PRAGMA foreign_keys=ON")
        db.execute("""
            INSERT INTO assets(id, sha256, storage_key, mime_type, width, height, byte_size)
            VALUES(1, 'sample', 'sample.png', 'image/png', 1, 1, 1)
        """)
        for table, (index, insert) in QUEUES.items():
            rows = db.execute(f"SELECT status, finished_at IS NOT NULL FROM {table} ORDER BY id").fetchall()
            assert rows == [("failed", 0), ("failed", 1)], rows  # Only interrupted work changed.
            check_queue(db, table, index, insert)
        assert not db.execute("PRAGMA foreign_key_check").fetchall()


def check_retries(root):
    data = root / "retries"
    with workbench(root, data) as api:
        api.request("/decks/import", {"title": "Retry", "slides": [{"title": "A"}, {"title": "B"}]}, status=201)
    with closing(sqlite3.connect(data / "slidebranch.db")) as db, db:
        db.execute("PRAGMA foreign_keys=ON")
        db.execute("""
            INSERT INTO generation_jobs(requirements_id, instruction, project_style_at_submission, provider, model, status)
            SELECT id, 'original', 'light', 'demo', 'first', 'queued' FROM slide_requirements WHERE slide_id=1
        """)
        db.execute("UPDATE generation_jobs SET status='running' WHERE id=1")
        db.execute("UPDATE generation_jobs SET status='failed' WHERE id=1")
        db.execute("""
            INSERT INTO generation_jobs(retry_of_job_id, provider, model, status)
            VALUES(1, 'demo', 'second', 'queued')
        """)
        db.execute("UPDATE generation_jobs SET status='running' WHERE id=2")
        db.execute("UPDATE generation_jobs SET status='failed' WHERE id=2")
    with workbench(root, data) as api:
        api.request("/slides/2/retry", {"job": 2}, status=404)
        api.request("/jobs/99999", status=404)
        api.request("/slides/1/requirements", {
            "revision": 1, "page_type": "内容", "content": "new", "required_text": "", "local_style": ""
        }, status=201)
        job = api.request("/slides/1/retry", {"job": 2}, status=201)["id"]
        for _ in range(100):
            result = api.request(f"/jobs/{job}")
            if result["status"] in ("failed", "succeeded"):
                break
            time.sleep(0.15)
        assert result["status"] == "succeeded" and result["retry_of_job_id"] == 2, result
        assert result["board_id"] == 1 and result["instruction"] == "original"
        assert result["model"] == "local-preview"
        via_view = next(j for j in api.request("/decks/1")["jobs"] if j["id"] == job)
        via_view.pop("parent_node_id")
        assert result == via_view
    with closing(sqlite3.connect(data / "slidebranch.db")) as db, db:
        db.execute("INSERT INTO workbench_identities(id,name,kind) VALUES(1,'fixture@example.test','cloud')")
        db.execute("UPDATE decks SET owner_id=1 WHERE id=1")
    with workbench(root, data) as api:
        api.request(f"/jobs/{job}", status=401)


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="queue-smoke-", dir=JAR.parent) as folder:
        smoke(Path(folder))
        check_retries(Path(folder))
    print("Upgrade, recovery, state transitions, FIFO indexes and scoped retry lookup passed.")
