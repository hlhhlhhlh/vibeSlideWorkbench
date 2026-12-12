"""Optional Windows integration test. Requires desktop PowerPoint and a packaged JAR."""
from pathlib import Path
from urllib.parse import urlencode
import struct
import tempfile
import time

from smoke_coursework import JAR, single_pixel_png, workbench


def export_sample(api):
    deck = api.request("/decks", {"title": "导入测试源文件"}, status=201)["id"]
    # Repeat the first color so a missing or misplaced duplicate is detectable.
    for color in [(200, 30, 50), (200, 30, 50), (10, 140, 230)]:
        slide = api.request(f"/decks/{deck}/slides", {}, status=201)["id"]
        node = api.request(f"/slides/{slide}/upload", single_pixel_png(color), status=201)["id"]
        api.request(f"/slides/{slide}/select", {"node": node})
    job = api.request(f"/decks/{deck}/exports", {"format": "pptx"}, status=201)["id"]
    for _ in range(120):
        export = api.request(f"/decks/{deck}")["exports"][0]
        if export["status"] == "succeeded":
            return api.request(f"/exports/{job}", binary=True)
        assert export["status"] != "failed", export
        time.sleep(0.25)
    raise AssertionError("PowerPoint export timed out")


def smoke(root):
    with workbench(root, root / "data") as api:
        sample = export_sample(api)
        title = "演示 & 测试 + 3 页"
        path = "/decks/import-pptx?" + urlencode({"title": title})
        api.request(path, b"invalid", status=400)
        api.request(path, api.request("/decks/import-template-xlsx", binary=True), status=400)
        assert len(api.request("/decks")["decks"]) == 1
        deck = api.request(path, sample, status=201, timeout=195)["id"]
        result = api.request(f"/decks/{deck}")
        assert result["deck"]["title"] == title
        assert [page["position"] for page in result["slides"]] == [1, 2, 3]
        assert len(result["nodes"]) == 3 and not result["jobs"]
        nodes = {node["id"]: node for node in result["nodes"]}
        images = []
        for page in result["slides"]:
            node = nodes[page["selected_node_id"]]
            assert node["slide_id"] == page["id"]
            image = api.request(f"/nodes/{node['id']}", binary=True)
            assert image.startswith(b"\x89PNG\r\n\x1a\n")
            assert struct.unpack(">II", image[16:24]) == (1920, 1080)
            images.append(image)
        assert images[0] == images[1] and images[1] != images[2]


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="pptx-smoke-", dir=JAR.parent) as directory:
        smoke(Path(directory))
    print("PPTX validation, page order, conversion and automatic image selection passed.")
