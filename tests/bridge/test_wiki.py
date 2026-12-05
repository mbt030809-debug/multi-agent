"""wiki-connect(작업 지식) 시험: 이력 누적, [[링크]]·백링크, 부분 문자열 검색, 태그, 마크다운 파일 내보내기.
실행: python3 -m unittest discover -s tests/bridge -v
"""
import glob
import importlib.util
import os
import tempfile
import unittest

ROOT = os.path.join(os.path.dirname(__file__), "..", "..")
spec = importlib.util.spec_from_file_location("mbta_bridge_wiki", os.path.join(ROOT, "scripts", "mbta-bridge.py"))
bridge = importlib.util.module_from_spec(spec)
spec.loader.exec_module(bridge)


class WikiTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        bridge.KNOWLEDGE_DB = os.path.join(self.tmp.name, "k.db")
        os.environ["MBTA_VAULT"] = os.path.join(self.tmp.name, "vault")

    def tearDown(self):
        os.environ.pop("MBTA_VAULT", None)
        self.tmp.cleanup()

    def test_같은_노트를_다시_기록하면_이력이_쌓이고_같은_내용은_늘지_않는다(self):
        bridge.record_knowledge("s1", "배터리", "첫 내용", project="p")
        bridge.record_knowledge("s1", "배터리", "둘째 내용", project="p")
        bridge.record_knowledge("s1", "배터리", "둘째 내용", project="p")
        note = bridge.get_wiki_note("s1")
        self.assertEqual(note["summary"], "둘째 내용")
        self.assertEqual([r["summary"] for r in note["revisions"]], ["둘째 내용", "첫 내용"])

    def test_링크와_백링크(self):
        bridge.record_knowledge("a", "핸드오프", "내용 A", project="p")
        bridge.record_knowledge("b", "배터리", "핸드오프 참고 [[핸드오프]] 와 [[없는노트]]", project="p")
        b = bridge.get_wiki_note("b")
        self.assertEqual([(x["title"], x["exists"]) for x in b["links"]], [("핸드오프", True), ("없는노트", False)])
        a = bridge.get_wiki_note("a")
        self.assertEqual([x["id"] for x in a["backlinks"]], ["b"])
        # 링크를 지우면 백링크도 사라짐
        bridge.record_knowledge("b", "배터리", "링크 없음", project="p")
        self.assertEqual(bridge.get_wiki_note("a")["backlinks"], [])

    def test_한국어_조사가_붙어도_부분_문자열로_찾는다(self):
        bridge.record_knowledge("a", "작업", "배터리가 빨리 닳는 문제", tags="전력", project="p")
        bridge.record_knowledge("b", "다른 일", "화면 회전", project="p")
        self.assertEqual([r["session_id"] for r in bridge.search_knowledge("배터리")], ["a"])
        self.assertEqual([r["session_id"] for r in bridge.search_knowledge("닳는")], ["a"])
        self.assertEqual(bridge.search_knowledge("없는말"), [])

    def test_태그와_프로젝트로_모아보기(self):
        bridge.record_knowledge("a", "A", "내용", tags="#전력, UI", project="p1")
        bridge.record_knowledge("b", "B", "내용", tags="UI", project="p2")
        tags = bridge.list_wiki_tags()
        self.assertEqual(tags["tags"][0], {"tag": "UI", "count": 2})
        self.assertEqual([r["session_id"] for r in bridge.search_knowledge("#전력")], ["a"])
        self.assertEqual([r["session_id"] for r in bridge.search_knowledge("", tag="UI", project="p2")], ["b"])

    def test_태그가_없는_재기록은_기존_태그를_지우지_않는다(self):
        bridge.record_knowledge("a", "A", "내용1", tags="UI", project="p")
        bridge.record_knowledge("a", "A", "내용2", project="p")
        self.assertEqual(bridge.get_wiki_note("a")["tags"], "UI")

    def test_마크다운_파일로_내보내고_제목이_바뀌면_옛_파일을_지운다(self):
        bridge.record_knowledge("abcdefgh1", "첫 제목", "본문", files=["x.kt"], tags="UI", project="proj")
        bridge.record_knowledge("zzzzzzzz2", "다른", "참조 [[첫 제목]]", project="proj")
        files = glob.glob(os.path.join(os.environ["MBTA_VAULT"], "proj", "*.md"))
        self.assertEqual(len(files), 2)
        first = next(f for f in files if "abcdefgh" in f)
        text = open(first, encoding="utf-8").read()
        self.assertIn('tags: ["UI"]', text)
        self.assertIn("## 백링크\n- [[다른--zzzzzzzz]]", text)  # 링크 대상 파일도 다시 써서 백링크가 들어감
        bridge.record_knowledge("abcdefgh1", "새 제목", "본문", project="proj")
        names = sorted(os.path.basename(f) for f in glob.glob(os.path.join(os.environ["MBTA_VAULT"], "proj", "*.md")))
        self.assertEqual(names, ["다른--zzzzzzzz.md", "새 제목--abcdefgh.md"])

    def test_저장_위치를_쓸_수_없어도_기록은_된다(self):
        os.environ["MBTA_VAULT"] = "/proc/nope/vault"
        bridge.record_knowledge("a", "A", "내용", project="p")
        self.assertEqual(bridge.get_wiki_note("a")["summary"], "내용")

    def test_기존_노트_전체_내보내기(self):
        bridge.record_knowledge("a", "A", "내용", project="p")
        for f in glob.glob(os.path.join(os.environ["MBTA_VAULT"], "*", "*.md")):
            os.remove(f)
        self.assertEqual(bridge.export_all_wiki()["count"], 1)

    def test_같은_파일_커밋_태그_핵심어로_관련_노트를_점수순으로_찾는다(self):
        bridge.record_knowledge("a", "배터리 절전", "배터리 절전 모드 핸드오프 개선", files=["Power.kt", "Main.kt"], tags="전력", project="p", commit_hash="abc123 fix")
        bridge.record_knowledge("b", "화면", "배터리 절전 핸드오프 확인", files=["Power.kt"], tags="전력", project="p", commit_hash="abc123 fix")
        bridge.record_knowledge("c", "전혀 다름", "회전 문제", files=["Other.kt"], project="p")
        rel = bridge.get_wiki_note("a")["related"]
        self.assertEqual([r["id"] for r in rel], ["b"])  # 같은 프로젝트만으로는 이어지지 않음
        self.assertTrue(any("파일 Power.kt" in x for x in rel[0]["reasons"]))
        self.assertTrue(any("커밋 abc123" in x for x in rel[0]["reasons"]))
        self.assertTrue(any(x.startswith("핵심어") for x in rel[0]["reasons"]))
        self.assertGreater(rel[0]["score"], 9)

    def test_색인_도입_전_노트도_처음_열때_색인된다(self):
        bridge.record_knowledge("a", "A", "배터리 절전 핸드오프", files=["x.kt"], project="p")
        bridge.record_knowledge("b", "B", "배터리 절전 핸드오프", files=["x.kt"], project="p")
        conn = bridge._knowledge_conn()
        conn.execute("DROP TABLE note_index")
        conn.commit()
        conn.close()
        self.assertEqual([r["id"] for r in bridge.get_wiki_note("a")["related"]], ["b"])

    def test_이웃_그래프는_중심_노트와_파일_노드를_담는다(self):
        bridge.record_knowledge("a", "배터리", "절전 핸드오프 개선", files=["x.kt"], project="p")
        bridge.record_knowledge("b", "화면", "절전 핸드오프 확인", files=["x.kt"], project="p")
        g = bridge.build_knowledge_mermaid(center="a")
        self.assertIn("flowchart LR", g)
        self.assertIn("x.kt", g)
        self.assertIn("class N0 center", g)
        self.assertIn("관련", g)
        self.assertIn("flowchart LR", bridge.build_knowledge_mermaid())  # 중심 없으면 기존 전체 그래프

    def test_마크다운에_관련_노트가_들어간다(self):
        bridge.record_knowledge("abcdefgh1", "A", "절전 핸드오프", files=["x.kt"], project="proj")
        bridge.record_knowledge("zzzzzzzz2", "B", "절전 핸드오프", files=["x.kt"], project="proj")
        text = open(glob.glob(os.path.join(os.environ["MBTA_VAULT"], "proj", "A--*.md"))[0], encoding="utf-8").read()
        self.assertIn("## 관련 노트\n- [[B--zzzzzzzz]]", text)


if __name__ == "__main__":
    unittest.main()
