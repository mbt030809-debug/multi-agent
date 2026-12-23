"""위키 파생 인덱스(trigram FTS5) 시험. 실제 Vault 는 건드리지 않고 임시 폴더만 씀.

실행: python3 -m unittest discover -s tests/bridge -v
"""
import hashlib
import os
import sys
import tempfile
import time
import unittest

sys.path.insert(0, os.path.dirname(__file__))
from _loader import load_bridge

bridge = load_bridge()
from mbta_wiki.index import WikiIndex  # noqa: E402

KNOWLEDGE_DB = os.path.expanduser("~/.local/share/mbta/knowledge.db")


def _sha(path):
    if not os.path.isfile(path):
        return None
    with open(path, "rb") as fh:
        return hashlib.sha256(fh.read()).hexdigest()


class WikiIndexTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.old_dir, self.old_git = bridge.WIKI_DIR, os.environ.get("MBTA_WIKI_GIT")
        self.old_lock = bridge.WIKI_LOCK_FILE
        bridge.WIKI_DIR = os.path.join(self.tmp.name, "wiki")
        bridge.WIKI_LOCK_FILE = os.path.join(self.tmp.name, "wiki.lock")
        os.environ["MBTA_WIKI_GIT"] = "0"
        self.db = os.path.join(self.tmp.name, "idx.db")
        self.sha_before = _sha(KNOWLEDGE_DB)
        bridge.wiki_record("projects/MbtA", "브리지를 8765 포트로 띄운다", "테스트")
        bridge.wiki_record("projects/MbtA", "예전 포트는 9000", "테스트")
        bridge.wiki_record("projects/MbtA", "새 포트 8765", "테스트", replaces="f2")
        bridge.wiki_record("concepts/규칙", "커밋은 메인만 한다", "테스트")
        self.idx = WikiIndex(self.db)

    def tearDown(self):
        bridge.WIKI_DIR, bridge.WIKI_LOCK_FILE = self.old_dir, self.old_lock
        if self.old_git is None:
            os.environ.pop("MBTA_WIKI_GIT", None)
        else:
            os.environ["MBTA_WIKI_GIT"] = self.old_git
        self.assertEqual(self.sha_before, _sha(KNOWLEDGE_DB), "knowledge.db 가 바뀌었습니다")
        self.tmp.cleanup()

    def test_rows_equal_fact_count(self):
        self.idx.rebuild(bridge.WIKI_DIR)
        self.assertEqual(self.idx.count(), 4)

    def test_korean_particle_match(self):
        self.idx.rebuild(bridge.WIKI_DIR)
        hits = self.idx.search("브리지를")
        self.assertTrue(any("8765" in h[3] for h in hits))
        self.assertTrue(self.idx.search("브리지"))  # 조사 없이도

    def test_short_word_particle_finds_fact_and_body(self):
        bridge.wiki_record("projects/MbtA", "브리지 빌드 완료", "테스트")
        with open(os.path.join(bridge.WIKI_DIR, "body.md"), "w", encoding="utf-8") as fh:
            fh.write("# body\n\n키보드 설명 본문\n접근성 안내\n")
        for query, word in (("빌드를", "빌드 완료"), ("키보드를", "키보드 설명"), ("접근성을", "접근성 안내")):
            hits = bridge.wiki_search_hits(query)
            self.assertTrue(any(word in h[3] for h in hits), query)
            self.assertIn(word, bridge.wiki_search_routed(query)["text"], query)
        self.assertEqual(bridge.wiki_search_hits("빌드용"), [])  # 조사가 아닌 끝 글자는 그대로

    def test_particle_query_with_direct_hit_is_unchanged(self):
        bridge.wiki_record("projects/MbtA", "빌드를 다시 한다", "테스트")
        bridge.wiki_record("projects/MbtA", "빌드 완료", "테스트")
        hits = bridge.wiki_search_hits("빌드를")
        self.assertEqual(len(hits), 1)
        self.assertIn("빌드를 다시 한다", hits[0][3])

    def test_two_char_like_fallback(self):
        self.idx.rebuild(bridge.WIKI_DIR)
        hits = self.idx.search("포트")
        self.assertEqual(len(hits), 3)
        self.assertFalse(hits[0][0])  # 현재 사실이 먼저
        self.assertTrue(hits[-1][0])  # 끝난 사실은 뒤

    def test_external_edit_auto_reindex(self):
        self.idx.rebuild(bridge.WIKI_DIR)
        self.assertEqual(self.idx.search("오케스트레이션"), [])
        path = os.path.join(bridge.WIKI_DIR, "concepts", "규칙.md")
        with open(path, "a", encoding="utf-8") as fh:
            fh.write("- [f2] 오케스트레이션 서브는 빌드 금지 | 출처: 수동 | 2026-12-14~\n")
        hits = self.idx.search("오케스트레이션")
        self.assertEqual(len(hits), 1)
        self.assertEqual(self.idx.count(), 5)
        os.unlink(path)  # 파일이 없어지면 행도 사라짐
        self.assertEqual(self.idx.search("오케스트레이션"), [])
        self.assertEqual(self.idx.count(), 3)

    def test_rebuild_after_db_delete_matches(self):
        self.idx.rebuild(bridge.WIKI_DIR)
        before = (self.idx.count(), self.idx.search("포트"), self.idx.search("브리지를"))
        os.unlink(self.db)
        self.idx.rebuild(bridge.WIKI_DIR)
        self.assertEqual(before, (self.idx.count(), self.idx.search("포트"), self.idx.search("브리지를")))

    def test_hybrid_falls_back_only_when_exact_empty(self):
        # 기존 검색에 걸리면 그대로(인덱스 없이)
        self.assertTrue(bridge.wiki_search_hits("브리지를"))
        self.assertFalse(os.path.exists(os.path.join(bridge.WIKI_DIR, ".wiki-index.db")))
        # 기존 검색 0건("브리지를 8765"는 같은 줄 AND 아님→기존은 OR 점수라 걸림) → 없는 낱말은 둘 다 0건
        self.assertEqual(bridge.wiki_search_hits("존재하지않는낱말"), [])
        self.assertIn("일치하는 사실이 없습니다", bridge.wiki_search("존재하지않는낱말"))

    def test_hybrid_fallback_hit(self):
        # 기존 검색은 단어 부분 문자열이라 못 찾는 경우: 띄어쓰기 없는 질의가 아니라 인덱스 조사 제거 폴백
        hits = bridge.wiki_search_hits("커밋은메인")
        self.assertEqual(hits, [])  # 둘 다 없음
        hits = bridge.wiki_search_hits("브리지를을")  # 기존 0건 → FTS 조사 제거("브리지를")
        self.assertTrue(hits)
        self.assertTrue(os.path.isfile(os.path.join(bridge.WIKI_DIR, ".wiki-index.db")))


if __name__ == "__main__":
    unittest.main()
