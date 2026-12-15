"""Run after mvn package: python tests/smoke_statistics.py."""
from contextlib import closing
from pathlib import Path
from zipfile import ZipFile
import io
import sqlite3
import tempfile

from smoke_coursework import JAR, workbench


def job(db, slide, price, *, retry=None, failed=False, day="2026-01-02"):
    requirement = db.execute("SELECT id FROM slide_requirements WHERE slide_id=?", (slide,)).fetchone()[0]
    task = db.execute("""
        INSERT INTO generation_jobs(requirements_id,instruction,retry_of_job_id,provider,model,
                                    status,unit_price_cents,created_at)
        VALUES(?,?,?,'demo','fixture','queued',?,?)
        """, (None if retry else requirement, None if retry else "test", retry, price, day + " 23:59:59")).lastrowid
    db.execute("UPDATE generation_jobs SET status='running' WHERE id=?", (task,))
    if not failed:
        db.execute("INSERT INTO image_nodes(own_asset_id,job_id) VALUES(1,?)", (task,))
    db.execute("UPDATE generation_jobs SET status=? WHERE id=?", ("failed" if failed else "succeeded", task))
    return task


def smoke(root):
    data = root / "workspace"
    with workbench(root, data) as api:
        def create(title, names):
            deck = api.request("/decks/import", {"title": title, "slides": [{"title": n} for n in names]}, status=201)["id"]
            return deck, [row["id"] for row in api.request(f"/decks/{deck}")["slides"]]

        deck, (a, b, c) = create("排名", ["封面", "相同标题", "相同标题"])
        other, (foreign,) = create("另一个项目", ["不可见"])

    # Seed priced attempts offline, including a retry whose source is outside the filter.
    with closing(sqlite3.connect(data / "slidebranch.db")) as db, db:
        db.execute("PRAGMA foreign_keys=ON")
        db.execute("INSERT INTO assets VALUES(1,'test','test.png','image/png',1,1,1,NULL,NULL)")
        source = job(db, a, 100, failed=True, day="2026-01-01")
        retry = job(db, a, 100, retry=source)
        job(db, b, 100)
        job(db, c, 50)
        job(db, c, None)
        job(db, c, 300, failed=True)
        for _ in range(30):
            job(db, a, 0)
        job(db, a, 500, day="2026-01-03")
        job(db, foreign, 700)
        db.execute("UPDATE slides SET deleted_at=CURRENT_TIMESTAMP WHERE id=?", (b,))
        db.execute("INSERT INTO workbench_identities(id,name,kind) VALUES(1,'fixture@example.test','cloud')")
        db.execute("UPDATE decks SET owner_id=1 WHERE id=?", (other,))

    with workbench(root, data) as api:
        base = f"/decks/{deck}/statistics"
        dates = "?from=2026-01-02&until=2026-01-02"
        report = api.request(base + dates)
        costs = report["costs"]
        assert [r["slide_id"] for r in costs] == [a, b, c]
        assert [r["cost_rank"] for r in costs] == [1, 1, 3]
        assert [r["share_pct"] for r in costs] == [40, 40, 20]
        assert [r["cumulative_cents"] for r in costs] == [100, 200, 250]
        assert report["totals"]["cents"] == 250 and costs[1]["deleted_at"] and costs[2]["unpriced"] == 2
        assert costs[0]["retries"] == 1 and sum(r["pages"] for r in report["pages"]) == 2
        assert api.request(base + "?from=2026-01-01&until=2026-01-01")["costs"][0]["share_pct"] is None
        detail = base + "-jobs" + dates + "&slide="
        first = api.request(detail + str(a))
        assert len(first["jobs"]) == 30 and first["nextBefore"] == first["jobs"][-1]["id"]
        second = api.request(detail + str(a) + "&before=" + str(first["nextBefore"]))
        assert second["nextBefore"] is None and [r["id"] for r in second["jobs"]] == [retry]
        assert second["jobs"][0]["retry_of_job_id"] == source
        assert len(api.request(detail + str(b))["jobs"]) == 1
        api.request(detail + str(foreign), status=404)
        api.request(detail + str(a) + "&before=0", status=400)
        api.request(f"/decks/{other}/statistics-jobs?slide={foreign}", status=401)
        with ZipFile(io.BytesIO(api.request(base + "-docx" + dates, binary=True))) as archive:
            xml = archive.read("word/document.xml").decode()
            assert "页面费用排行" in xml and "已删除" in xml and "2.50" in xml


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="statistics-smoke-", dir=JAR.parent) as directory:
        smoke(Path(directory))
    print("Page cost ranks, shares, cumulative costs, retry details, access checks and Word passed.")
