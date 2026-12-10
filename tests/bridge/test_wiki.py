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

    def test_마크다운에_관련_노트가_들어간다(self):
        bridge.record_knowledge("abcdefgh1", "A", "절전 핸드오프", files=["x.kt"], project="proj")
        bridge.record_knowledge("zzzzzzzz2", "B", "절전 핸드오프", files=["x.kt"], project="proj")
        text = open(glob.glob(os.path.join(os.environ["MBTA_VAULT"], "proj", "A--*.md"))[0], encoding="utf-8").read()
        self.assertIn("## 관련 노트\n- [[B--zzzzzzzz]]", text)

    def test_앱이_붙인_머리말은_걷고_앱_내부_요청은_기록하지_않는다(self):
        self.assertEqual(bridge._note_prompt("[프로젝트 컨텍스트]\n- 작업 경로: ~/x\n\n진행해"), "진행해")
        self.assertEqual(bridge._note_prompt("너는 이 작업의 지휘자다.\n...\n\n[사용자 요청]\n배터리 고쳐줘"), "배터리 고쳐줘")
        bridge._auto_record("a", "아래 대화를 다음 턴에서도 맥락 손실 없이 이어갈 수 있도록 요약", "요약", "")
        bridge._auto_record("b", "너는 지휘자의 지시를 받아 일하는 서브에이전트 's1'다", "보고", "")
        self.assertIsNone(bridge.get_wiki_note("a"))
        self.assertIsNone(bridge.get_wiki_note("b"))
        bridge._auto_record("c", "[프로젝트 컨텍스트]\n- 작업 경로: ~/x\n\n배터리 절전 고쳐줘", "고쳤습니다", "")
        self.assertEqual(bridge.get_wiki_note("c")["title"], "배터리 절전 고쳐줘")

    def test_RAG_글은_질문과_맞는_노트만_담고_자기_노트와_무관한_질문은_뺀다(self):
        bridge.record_knowledge("a", "배터리 절전", "배터리 절전 모드 핸드오프 개선했습니다", files=["Power.kt"], project="p")
        bridge.record_knowledge("b", "다른 화면", "화면 회전 문제", files=["Power.kt"], project="p")
        ctx = bridge.wiki_context("배터리가 왜 빨리 닳아? 절전은?", project="p")
        self.assertIn("배터리 절전", ctx)
        self.assertTrue(ctx.startswith("[작업 위키"))
        self.assertIn("(연결) 다른 화면", ctx)  # 같은 파일로 이어진 노트
        self.assertEqual(bridge.wiki_context("오늘 날씨 어때", project="p"), "")
        self.assertNotIn("배터리 절전", bridge.wiki_context("배터리 절전", project="p", exclude="a"))  # 지금 세션의 노트는 이미 대화에 있음

    def test_흔한_단어만_겹치면_RAG에_넣지_않는다(self):
        for i in range(10):
            bridge.record_knowledge(f"n{i}", f"작업 {i}", f"작업 진행 내용 {i}", project="p")
        bridge.record_knowledge("x", "특별한 노트", "배터리 절전 핸드오프", project="p")
        self.assertEqual(bridge.wiki_context("작업 진행", project="p"), "")  # 모든 노트에 나오는 단어
        self.assertIn("특별", bridge.wiki_context("배터리 절전", project="p"))

    def test_자동_주입은_짧은_요청에는_붙이지_않고_같은_프로젝트_노트만_쓴다(self):
        bridge.record_knowledge("a", "배터리 절전 작업", "배터리 절전 모드 핸드오프 개선했습니다", project="MbtA")
        bridge.record_knowledge("b", "배터리 절전 만화", "배터리 절전 만화앱 푸시 알림", project="comic", files=["x"])
        bridge.record_knowledge("d", "Keep going", "배터리 절전 이어서", project="MbtA")
        # 자동(strict): 짧은 요청은 아무것도 붙이지 않음
        self.assertEqual(bridge.wiki_context("푸시", project="MbtA", strict=True), "")
        auto = bridge.wiki_context("배터리 절전 어떻게 했지", project="MbtA", strict=True)
        self.assertIn("배터리 절전 작업", auto)
        self.assertNotIn("만화", auto)          # 다른 프로젝트 노트는 자동으로 섞지 않음
        self.assertNotIn("Keep going", auto)    # 내용 없는 채찍 노트
        # AI 가 직접 조회(explicit)할 때는 프로젝트를 넘나들 수 있음
        self.assertIn("배터리 절전 만화", bridge.wiki_context("배터리 절전 만화", project="MbtA", min_score=1))

    def test_Keep_going_뿐인_노트는_잡음(self):
        self.assertTrue(bridge._is_noise_note("Keep going"))
        self.assertFalse(bridge._is_noise_note("배터리 절전 고쳐줘"))

    def test_통계에_색인_개수가_나온다(self):
        bridge.record_knowledge("a", "A", "내용 절전", files=["x.kt"], tags="UI", project="p")
        st = bridge.list_wiki_tags()["stats"]
        self.assertEqual(st["notes"], 1)
        self.assertEqual(st["index"]["file"], 1)

    def test_전체_그래프는_노트끼리의_강한_연결을_노드와_링크로_준다(self):
        bridge.record_knowledge("a", "배터리\n절전", "절전 핸드오프 개선", files=["x.kt"], project="p1")
        bridge.record_knowledge("b", "화면", "절전 핸드오프 확인", files=["x.kt"], project="p2")
        bridge.record_knowledge("c", "혼자", "전혀 다른 이야기", project="p2")
        g = bridge.build_knowledge_graph()
        self.assertEqual(sorted(n["id"] for n in g["nodes"]), ["a", "b"])  # 연결 없는 노트는 뺌
        self.assertEqual({n["id"]: n["project"] for n in g["nodes"]}, {"a": "p1", "b": "p2"})
        self.assertEqual({n["title"] for n in g["nodes"]}, {"배터리 절전", "화면"})  # 제목은 한 줄
        self.assertTrue(all(n["degree"] == 1 for n in g["nodes"]))
        self.assertEqual([(l["source"], l["target"]) for l in g["links"]] in ([("a", "b")], [("b", "a")]), True)

    def test_이웃_그래프는_중심_노트를_표시하고_이웃을_담는다(self):
        bridge.record_knowledge("a", "배터리", "절전 핸드오프 개선", files=["x.kt"], project="p")
        bridge.record_knowledge("b", "화면", "절전 핸드오프 확인", files=["x.kt"], project="p")
        bridge.record_knowledge("c", "혼자", "다른 이야기", project="p")
        g = bridge.build_knowledge_graph(center="a")
        self.assertEqual([n["id"] for n in g["nodes"] if n["center"]], ["a"])
        self.assertEqual(sorted(n["id"] for n in g["nodes"]), ["a", "b"])
        alone = bridge.build_knowledge_graph(center="c")  # 연결이 없어도 중심 노트는 보임
        self.assertEqual([n["id"] for n in alone["nodes"]], ["c"])
        self.assertEqual(alone["links"], [])

    def test_위키_조회_결과_되돌림과_안내는_노트로_남기지_않는다(self):
        bridge._auto_record("a", "[위키 조회 결과: 배터리]\n- 기록\n\n위 결과를 참고해 답해라", "답", "")
        bridge._auto_record("b", "[작업 위키 안내] 이 앱에는 위키가 있다.\n\n배터리 고쳐줘", "고침", "")
        self.assertIsNone(bridge.get_wiki_note("a"))
        self.assertEqual(bridge.get_wiki_note("b")["title"], "배터리 고쳐줘")

    def test_AI가_직접_조회하면_점수_기준을_낮춘다(self):
        bridge.record_knowledge("a", "작업", "배터리 최적화 내용", project="p")
        self.assertEqual(bridge.wiki_context("배터리"), "")  # 본문에만 한 번 나오면 자동 기준(2점)에 못 미침
        self.assertIn("배터리 최적화", bridge.wiki_context("배터리", min_score=1))

    def test_폴더_목록과_검색은_앱_내부_노트를_빼고_프로젝트_없는_노트는_대시_폴더에_둔다(self):
        bridge.record_knowledge("a", "배터리", "절전 내용", project="p1")
        bridge.record_knowledge("b", "프로젝트 없음", "내용", project="")
        bridge.record_knowledge("n", "너는 이 작업의 지휘자다. 서브", "지시문", project="p1")  # 예전에 저장된 앱 내부 노트
        tags = bridge.list_wiki_tags()
        self.assertEqual({p["project"]: p["count"] for p in tags["projects"]}, {"p1": 1, "-": 1})
        self.assertEqual([r["session_id"] for r in bridge.search_knowledge("", project="p1")], ["a"])
        self.assertEqual([r["session_id"] for r in bridge.search_knowledge("", project="-")], ["b"])

    def test_짧은_명령은_노트로_저장하지_않고_Keep_going_노트는_검색에서_뺀다(self):
        for short in ("푸시", "Keep going", "keep going"):
            bridge._auto_record("c1", "[프로젝트 컨텍스트]\n- 작업 경로: ~/x\n\n[사용자 요청]\n" + short, "답", "")
        self.assertEqual(bridge.search_knowledge("", limit=10), [])  # 저장 자체를 안 함
        bridge.record_knowledge("old", "Keep going", "Q: Keep going", project="")  # 예전에 저장된 것은 검색에서 뺌
        self.assertEqual(bridge.search_knowledge("", limit=10), [])
        bridge._auto_record("c2", "배터리 절전 모드 핸드오프 고쳐줘", "고쳤습니다", "")
        self.assertEqual([r["session_id"] for r in bridge.search_knowledge("", limit=10)], ["c2"])

    def test_자동_주입은_짧은_요청과_다른_프로젝트_노트를_붙이지_않는다(self):
        bridge.record_knowledge("a", "배터리 절전 수정", "배터리 절전 모드 핸드오프 개선", files=["Power.kt"], project="MbtA")
        bridge.record_knowledge("b", "배터리 절전 만화앱", "배터리 절전 모드 핸드오프 개선", files=["Power.kt"], project="comic")
        long_q = "배터리 절전 모드 핸드오프 어떻게 했지"
        auto = bridge.wiki_context(long_q, project="MbtA", strict=True)
        self.assertIn("MbtA", auto)
        self.assertNotIn("comic", auto)                                     # 자동 주입은 같은 프로젝트만
        self.assertIn("comic", bridge.wiki_context(long_q, project="MbtA", strict=False))  # AI 가 직접 조회하면 전체
        self.assertEqual(bridge.wiki_context("푸시", project="MbtA", strict=True), "")      # 짧은 요청에는 붙이지 않음

    def test_볼트의_md가_원본이라_DB가_없어도_복구되고_링크도_다시_이어진다(self):
        bridge.record_knowledge("a", "핸드오프", "내용 A", project="p")
        bridge.record_knowledge("b", "배터리", "참고 [[핸드오프]]", project="p")
        os.remove(bridge.KNOWLEDGE_DB)
        bridge._VAULT_SIG = None
        self.assertEqual(bridge.get_wiki_note("b")["links"][0]["id"], "a")
        self.assertEqual(bridge.get_wiki_note("a")["backlinks"][0]["id"], "b")

    def test_옵시디언에서_직접_만들고_고친_md가_반영된다(self):
        vault = os.environ["MBTA_VAULT"]
        os.makedirs(os.path.join(vault, "메모"))
        path = os.path.join(vault, "메모", "손으로 쓴 글.md")
        open(path, "w", encoding="utf-8").write("# 손으로 쓴 글\n\n첫 줄 [[없는 글]]\n")
        bridge._VAULT_SIG = None
        found = bridge.search_knowledge("손으로")
        self.assertEqual([r["project"] for r in found], ["메모"])
        nid = found[0]["session_id"]
        open(path, "w", encoding="utf-8").write("# 손으로 쓴 글\n\n고친 줄\n")
        os.utime(path, (1, 2_000_000_000))
        self.assertEqual(bridge.get_wiki_note(nid)["summary"], "고친 줄")
        self.assertEqual(len(bridge.get_wiki_note(nid)["revisions"]), 2)

    def test_AI가_wiki_write로_쓰면_md가_생기고_같은_제목은_덮어쓴다(self):
        nid, path = bridge.write_wiki_note("결정", "첫 본문", "p", "a, b")
        self.assertTrue(path.startswith(os.environ["MBTA_VAULT"]) and os.path.exists(path))
        bridge.write_wiki_note("연결", "위 결정 [[결정]] 참고", "p")
        nid2, _ = bridge.write_wiki_note("결정", "둘째 본문", "p")
        self.assertEqual(nid, nid2)
        note = bridge.get_wiki_note(nid)
        self.assertEqual(note["summary"], "둘째 본문")
        self.assertEqual(len(note["revisions"]), 2)
        self.assertEqual(len(note["backlinks"]), 1)
        with self.assertRaises(ValueError):
            bridge.write_wiki_note("", "본문")


if __name__ == "__main__":
    unittest.main()
