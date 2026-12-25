import copy
import importlib.util
import json
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location("a2ui_watch", ROOT / "scripts" / "a2ui_watch.py")
watch = importlib.util.module_from_spec(spec)
spec.loader.exec_module(watch)


def state(catalog, path="catalogs/basic/v1/catalog.json", versions=None):
    return {
        "commit": "0" * 40,
        "versions": versions or {"v1.0": "current"},
        "catalogs": {"basic": {"path": path, "lines": sorted(watch.flatten(catalog))}},
        "schemas": {},
    }


CATALOG = {
    "title": "Basic",
    "components": {"Text": {"description": "글", "properties": {"text": {"type": "string"}, "variant": {"enum": ["body", "caption"]}}}},
}


class A2UiWatchTest(unittest.TestCase):
    def changes(self, edit):
        after = copy.deepcopy(CATALOG)
        edit(after)
        return watch.differences(state(CATALOG), state(after))

    def test_설명과_순서만_바뀌면_알리지_않는다(self):
        def edit(c):
            c["title"] = "New"
            c["components"]["Text"]["description"] = "다른 설명"
            c["components"]["Text"]["properties"]["variant"]["enum"].reverse()
        self.assertEqual([], self.changes(edit))

    def test_새_구성_요소와_속성과_값을_알린다(self):
        def edit(c):
            c["components"]["Badge"] = {"type": "object"}
            c["components"]["Text"]["properties"]["title"] = {"type": "string"}
            c["components"]["Text"]["properties"]["variant"]["enum"] = ["body", "code"]
        self.assertEqual([
            "[목록] basic + .components.Badge.type = object",
            "[목록] basic + .components.Text.properties.title.type = string",
            "[목록] basic + .components.Text.properties.variant.enum = code",
            "[목록] basic - .components.Text.properties.variant.enum = caption",
        ], self.changes(edit))

    def test_버전과_새_목록을_알린다(self):
        after = state(CATALOG, versions={"v1.0": "previous", "v1.1": "current"})
        after["catalogs"]["maps"] = {"path": "catalogs/maps/v1/catalog.json", "lines": []}
        self.assertEqual([
            "[버전] v1.0: current → previous",
            "[버전] v1.1: 없음 → current",
            "[목록] maps: 새로 생김 catalogs/maps/v1/catalog.json",
        ], watch.differences(state(CATALOG), after))

    def test_가장_높은_버전의_목록을_고른다(self):
        paths = [f"catalogs/basic/{v}/catalog.json" for v in ("v0_9", "v1", "v0_9_1", "v1_10", "v1_2")] + ["catalogs/mcp/catalog.json"]
        self.assertEqual({"basic": "catalogs/basic/v1_10/catalog.json"}, watch.newest(paths, r"catalogs/([^/]+)/(v[^/]+)/catalog\.json"))

    def test_기준_파일을_읽을_수_있고_스스로와는_다르지_않다(self):
        baseline = json.loads(watch.BASELINE.read_text(encoding="utf-8"))
        self.assertIn("basic", baseline["catalogs"])
        self.assertEqual([], watch.differences(baseline, baseline))


if __name__ == "__main__":
    unittest.main()
