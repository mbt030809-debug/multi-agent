"""Phase 4 raw/ Scoped RAG 단위·보안·불변성 테스트."""
import hashlib
import os
import tempfile
import unittest

from _loader import load_bridge


def _tree_hashes(root):
    out = {}
    for dp, dns, fns in os.walk(root):
        dns.sort()
        for fn in sorted(fns):
            full = os.path.join(dp, fn)
            rel = os.path.relpath(full, root).replace("\\", "/")
            h = hashlib.sha256()
            with open(full, "rb") as fh:
                h.update(fh.read())
            out[rel] = h.hexdigest()
    return out


class TestRawScopedRag(unittest.TestCase):
    def setUp(self):
        self.bridge = load_bridge()
        self.tmp = tempfile.TemporaryDirectory()
        self.wiki_dir = os.path.join(self.tmp.name, "wiki")
        self.raw_dir = os.path.join(self.tmp.name, "raw")
        os.makedirs(self.wiki_dir, exist_ok=True)
        os.makedirs(os.path.join(self.raw_dir, "daily"), exist_ok=True)
        os.makedirs(os.path.join(self.raw_dir, "notes"), exist_ok=True)

        self._orig_wiki = self.bridge.WIKI_DIR
        self._orig_lock = self.bridge.WIKI_LOCK_FILE
        self.bridge.WIKI_DIR = self.wiki_dir
        self.bridge.WIKI_LOCK_FILE = os.path.join(self.tmp.name, "wiki.lock")

        # raw/ 테스트 파일 (정상 + 제외 대상 + 민감 정보 포함)
        with open(os.path.join(self.raw_dir, "daily", "2026-12-09.md"), "w", encoding="utf-8") as fh:
            fh.write(
                "# 2026-12-09 작업 로그\n\n"
                "## 브리지 포트 설정\n"
                "가상화면 디버깅과 브리지 포트 19842 바인딩 확인 완료.\n"
                "token=supersecretvalue123456\n"
                "github_pat_11ABCDEF1234567890_abcdefghijklmnopqrstuv\n"
            )
        with open(os.path.join(self.raw_dir, "notes", "other.md"), "w", encoding="utf-8") as fh:
            fh.write("# 기타 메모\n\n가상화면 디버깅과는 다른 일반 노트와 19842 포트 언급.\n")
        # 제외되어야 할 파일들
        with open(os.path.join(self.raw_dir, ".env"), "w", encoding="utf-8") as fh:
            fh.write("SECRET_MARKER=env_must_never_be_indexed\n")
        with open(os.path.join(self.raw_dir, "api_token.txt"), "w", encoding="utf-8") as fh:
            fh.write("token_file_must_never_be_indexed\n")
        with open(os.path.join(self.raw_dir, "release_key.md"), "w", encoding="utf-8") as fh:
            fh.write("key_file_must_never_be_indexed\n")

        # 위키 페이지 (출처로 2026-12-09 연결)
        self.bridge.wiki_record("projects/mbta", "브리지 기본 포트 정책 확정", "daily/2026-12-09.md")

    def tearDown(self):
        self.bridge.WIKI_DIR = self._orig_wiki
        self.bridge.WIKI_LOCK_FILE = self._orig_lock
        self.tmp.cleanup()

    def test_raw_ingest_excludes_secrets_and_preserves_sha256(self):
        before = _tree_hashes(self.raw_dir)
        stats = self.bridge.wiki_raw_ingest(rebuild=True)
        after = _tree_hashes(self.raw_dir)

        self.assertEqual(before, after, "raw/ 파일은 인덱싱 전후 SHA-256이 완전히 동일해야 함")
        self.assertEqual(stats["files"], 2)
        self.assertGreaterEqual(stats["chunks"], 2)

        # 제외 파일은 검색 불가
        self.assertEqual(self.bridge.wiki_raw_search("env_must_never_be_indexed"), [])
        self.assertEqual(self.bridge.wiki_raw_search("token_file_must_never_be_indexed"), [])
        self.assertEqual(self.bridge.wiki_raw_search("key_file_must_never_be_indexed"), [])

        # 본문 내 시크릿은 마스킹됨
        self.assertEqual(self.bridge.wiki_raw_search("supersecretvalue123456"), [])
        self.assertEqual(self.bridge.wiki_raw_search("11ABCDEF1234567890"), [])
        hits = self.bridge.wiki_raw_search("바인딩")
        self.assertTrue(hits)
        self.assertIn("[REDACTED]", hits[0]["snippet"])
        self.assertNotIn("supersecretvalue123456", hits[0]["snippet"])

    def test_scoped_search_narrows_to_wiki_sources(self):
        self.bridge.wiki_raw_ingest(rebuild=True)
        # scope 없이 검색하면 2개 파일 모두 19842 포함
        unscoped = self.bridge.wiki_raw_search("19842")
        self.assertEqual(len({h["rel_path"] for h in unscoped}), 2)

        # projects/mbta 로 scope 지정 시 출처 daily/2026-12-09.md 만 우선 반환
        scoped = self.bridge.wiki_raw_search("19842", pages=["projects/mbta"])
        self.assertTrue(scoped)
        self.assertTrue(all(h["scoped"] for h in scoped))
        self.assertEqual({h["rel_path"] for h in scoped}, {"daily/2026-12-09.md"})

    def test_korean_trigram_and_two_char_and_particle_trim(self):
        self.bridge.wiki_raw_ingest(rebuild=True)
        self.assertTrue(self.bridge.wiki_raw_search("가상화면"))
        self.assertTrue(self.bridge.wiki_raw_search("포트"))
        self.assertTrue(self.bridge.wiki_raw_search("가상화면을"))

    def test_same_text_in_copies_is_returned_once(self):
        # 같은 문서를 여러 번 넣으면 머리의 넣은 시각만 다르고 본문은 같음
        folder = os.path.join(self.raw_dir, "imports")
        os.makedirs(folder)
        for i in range(1, 5):
            with open(os.path.join(folder, f"copy{i}.md"), "w", encoding="utf-8") as fh:
                fh.write(f"# 문서\n\n- 넣은 시각: 20:07:3{i}\n\n## 본문\n고양이 사료 급여량 안내\n")
        hits = self.bridge.wiki_raw_search("급여량")
        self.assertEqual([h["rel_path"] for h in hits], ["imports/copy1.md"])
        # 낱말이 하나라도 든 글을 찾을 때도 같음
        hits = self.bridge.wiki_raw_search("급여량 없는낱말")
        self.assertEqual([h["rel_path"] for h in hits], ["imports/copy1.md"])
        # 먼저 나오던 파일이 지워져도 남은 사본에서 찾음
        os.remove(os.path.join(folder, "copy1.md"))
        hits = self.bridge.wiki_raw_search("급여량")
        self.assertEqual([h["rel_path"] for h in hits], ["imports/copy2.md"])

    def test_router_wiki_then_rag_falls_back_to_raw(self):
        # 위키에는 없는 키워드("바인딩")지만 raw/에는 있음 → WIKI_THEN_RAG 로 원문 반환
        res = self.bridge.wiki_search_routed("바인딩", mode="auto")
        self.assertEqual(res["route"], "WIKI_THEN_RAG")
        self.assertTrue(res["raw_hits"])
        self.assertIn("원문(raw):", res["text"])
        self.assertIn("[경로: WIKI_THEN_RAG]", res["text"])


if __name__ == "__main__":
    unittest.main()
