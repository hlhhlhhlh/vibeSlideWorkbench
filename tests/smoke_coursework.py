"""Run after mvn package: python tests/smoke_coursework.py."""
from contextlib import closing, contextmanager
from pathlib import Path
from zipfile import ZipFile
import io
import json
import os
import re
import sqlite3
import subprocess
import tempfile
import time
import urllib.error
import urllib.request

JAR = Path(__file__).resolve().parents[1] / "target" / "slidebranch.jar"
JAVA = (
    Path(os.environ["JAVA_HOME"]) / "bin" / ("java.exe" if os.name == "nt" else "java")
    if os.environ.get("JAVA_HOME") else "java"
)
OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}))


@contextmanager
def workbench(root, data):
    env = {key: value for key, value in os.environ.items()
           if not key.startswith(("SLIDEBRANCH_", "RIGHTAPI_", "IMAGE_"))}
    env.update(SLIDEBRANCH_DATA=str(data), SLIDEBRANCH_PORT="0")
    log = root / "server.log"
    with log.open("wb") as output:
        process = subprocess.Popen(
            [str(JAVA), "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
             "-jar", str(JAR), "--exit-on-stdin-close"],
            cwd=root, env=env, stdin=subprocess.PIPE, stdout=output, stderr=output,
        )
        try:
            for _ in range(120):
                message = log.read_text(encoding="utf-8", errors="replace")
                match = re.search(r"http://127\.0\.0\.1:(\d+)", message)
                if match:
                    yield API(int(match.group(1)))
                    return
                assert process.poll() is None, message
                time.sleep(0.2)
            raise AssertionError("Workbench startup timed out\n" + message)
        finally:
            process.stdin.close()
            try:
                process.wait(timeout=20)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait()


class API:
    def __init__(self, port):
        self.base = f"http://127.0.0.1:{port}/api"

    def request(self, path, data=None, *, status=200, binary=False, method=None):
        headers = {"X-SlideBranch": "1"}
        if isinstance(data, dict):
            headers["Content-Type"] = "application/json"
            data = json.dumps(data).encode()
        request = urllib.request.Request(self.base + path, data=data, headers=headers, method=method)
        try:
            with OPENER.open(request, timeout=15) as response:
                assert response.status == status, response.read()
                return response.read() if binary else json.load(response)
        except urllib.error.HTTPError as error:
            with error:
                body = error.read()
                assert error.code == status, (path, error.code, body)
                return json.loads(body)


def invalid_workbook(workbook):
    # Preserve the first valid page and invalidate the second to exercise transaction rollback.
    damaged = io.BytesIO()
    with ZipFile(io.BytesIO(workbook)) as original, ZipFile(damaged, "w") as changed:
        for name in original.namelist():
            data = original.read(name)
            if name == "xl/sharedStrings.xml":
                assert "章节".encode() in data
                data = data.replace("章节".encode(), "无效的页面类型".encode())
            changed.writestr(name, data)
    return damaged.getvalue()


def smoke(root):
    data = root / "workspace"
    with workbench(root, data) as api:
        template = api.request("/decks/import-template-xlsx", binary=True)
        sample = api.request("/decks/import-xlsx", template, status=201)["id"]
        assert api.request(f"/decks/{sample}")["deck"]["title"] == "示例演示稿"

        source = {
            "title": "课设演示", "style": "白底",
            "slides": [
                {"title": "封面", "page_type": "封面", "required_text": "课设演示"},
                {"title": "数据关系", "page_type": "章节", "content": "关系模型", "local_style": "蓝色"},
            ],
        }
        deck = api.request("/decks/import", source, status=201)["id"]
        workbook = api.request(f"/decks/{deck}/workbook", binary=True)
        copy = api.request("/decks/import-xlsx", workbook, status=201)["id"]
        restored = api.request(f"/decks/{copy}")
        assert restored["deck"]["style"] == source["style"]
        assert [page["position"] for page in restored["slides"]] == [1, 2]
        for expected, page in zip(source["slides"], restored["slides"]):
            assert all(page[field] == value for field, value in expected.items())

        api.request("/decks/import-xlsx", invalid_workbook(workbook), status=400)
        api.request("/decks/import-xlsx", b"invalid", status=400)
        assert len(api.request("/decks")["decks"]) == 3

        slide = api.request(f"/decks/{deck}")["slides"][0]["id"]
        job = api.request(f"/slides/{slide}/generate", {}, status=201)["id"]
        for _ in range(120):
            result = api.request(f"/jobs/{job}")
            if result["status"] == "succeeded":
                break
            assert result["status"] != "failed", result
            time.sleep(0.25)
        else:
            raise AssertionError("Demo generation timed out")
        node = api.request(f"/decks/{deck}")["nodes"][0]["id"]
        api.request(f"/slides/{slide}/select", {"node": node})
        day = result["created_at"][:10]
        stats = api.request(f"/decks/{deck}/statistics?from={day}&until={day}")
        assert stats["totals"]["jobs"] == stats["totals"]["succeeded"] == 1
        assert stats["models"][0]["jobs"] == stats["days"][0]["jobs"] == 1
        assert sum(page["adopted"] for page in stats["pages"]) == 1
        assert api.request(f"/decks/{sample}/statistics")["totals"]["jobs"] == 0
        api.request(f"/decks/{deck}/statistics?from=2025-02-30&until=2025-03-01", status=400)
        report = api.request(f"/decks/{deck}/statistics-docx?from={day}&until={day}", binary=True)
        with ZipFile(io.BytesIO(report)) as archive:
            xml = archive.read("word/document.xml").decode()
            assert all(text in xml for text in [source["title"], "local-preview", day, "按模型"])

    # Simulate a project owned by a cloud account to verify anonymous access is denied.
    with closing(sqlite3.connect(data / "slidebranch.db")) as connection, connection:
        assert connection.execute("PRAGMA user_version").fetchone() == (12,)
        connection.execute("INSERT INTO cloud_accounts(id,email) VALUES(1,'fixture@example.test')")
        connection.execute("UPDATE decks SET owner_id=1 WHERE id=?", (copy,))
    with workbench(root, data) as api:
        for endpoint in ("workbook", "statistics", "statistics-docx"):
            api.request(f"/decks/{copy}/{endpoint}", status=401)


if __name__ == "__main__":
    assert JAR.is_file(), "Build the application with mvn package first."
    with tempfile.TemporaryDirectory(prefix="coursework-smoke-", dir=JAR.parent) as directory:
        smoke(Path(directory))
    print("Excel round trip, transaction rollback, report and project permissions passed.")
