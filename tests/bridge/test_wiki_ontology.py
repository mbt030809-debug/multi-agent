"""Phase 2 온톨로지 관계(wiki_edges) 테스트."""
import datetime
import http.server
import json
import os
import sys
import tempfile
import threading
import unittest
import urllib.error
import urllib.parse
import urllib.request

sys.path.insert(0, os.path.dirname(__file__))
from _loader import load_bridge

bridge = load_bridge()
from mbta_wiki import ontology

TODAY = datetime.date.today().isoformat()


class WikiOntologyUnitTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.old_dir = bridge.WIKI_DIR
        bridge.WIKI_DIR = os.path.join(self.tmp.name, "wiki")

    def tearDown(self):
        bridge.WIKI_DIR = self.old_dir
        self.tmp.cleanup()

    def _page_text(self, rel):
        with open(os.path.join(bridge.WIKI_DIR, rel + ".md"), encoding="utf-8") as fh:
            return fh.read()

    def test_class_inference(self):
        self.assertEqual(ontology.infer_class("projects/MbtA"), "Project")
        self.assertEqual(ontology.infer_class("concepts/workflow"), "Rule")
        self.assertIsNone(ontology.infer_class("notes/misc"))
        self.assertIsNone(ontology.infer_class(""))

    def test_predicate_enum_validation(self):
        for pred in ontology.PREDICATES:
            self.assertEqual(
                ontology.validate_relation({"predicate": pred, "target": "[[projects/MbtA]]"}),
                (pred, "projects/MbtA"),
            )
        self.assertIsNone(ontology.validate_relation(None))
        self.assertIsNone(ontology.validate_relation({}))
        for bad in (
            {"predicate": "depends on", "target": "projects/MbtA"},
            {"predicate": "unknown_rel", "target": "projects/MbtA"},
            {"predicate": "depends_on", "target": "  "},
            "depends_on -> projects/MbtA",
        ):
            with self.assertRaises(ValueError):
                ontology.validate_relation(bad)

    def test_no_relation_is_byte_identical_to_legacy(self):
        bridge.wiki_record("projects/MbtA", "포트는 8765", "scripts/mbta-bridge.py")
        expected = f"# projects/MbtA\n\n- [f1] 포트는 8765 | 출처: scripts/mbta-bridge.py | {TODAY}~\n"
        self.assertEqual(self._page_text("projects/MbtA"), expected)
        # 관계가 없을 때는 wiki_read 에 '관계:' 줄이 붙지 않아야 함
        self.assertNotIn("관계:", bridge.wiki_read("projects/MbtA"))

    def test_relation_records_edge_and_resolves_missing_to_active(self):
        with self.assertRaises(ValueError):
            bridge.wiki_record(
                "projects/MbtA",
                "컴팩트 의존",
                "src/a.kt",
                relation={"predicate": "bad_pred", "target": "concepts/compact"},
            )

        bridge.wiki_record(
            "projects/MbtA",
            "55분 유휴 컴팩트",
            "AppPrefs.kt",
            relation={"predicate": "depends_on", "target": "concepts/compact"},
        )
        # 대상 페이지가 아직 없으므로 status='missing'
        edges = bridge.wiki_edges("projects/MbtA")
        self.assertEqual(
            edges,
            [{
                "src_page": "projects/MbtA",
                "src_fact": "f1",
                "predicate": "depends_on",
                "dst_page": "concepts/compact",
                "status": "missing",
            }],
        )
        # [[대상]] 링크와 wiki_graph 에도 일치
        graph = bridge.wiki_graph()
        self.assertIn({"source": "projects/MbtA", "target": "concepts/compact"}, graph["edges"])

        # 대상 페이지 생성 후 재조회하면 status='active' 로 승격 및 정규화
        bridge.wiki_record("concepts/Compact", "컴팩트 규칙", "docs/spec.md")
        edges_after = bridge.wiki_edges("projects/MbtA")
        self.assertEqual(edges_after[0]["status"], "active")
        self.assertEqual(edges_after[0]["dst_page"], "concepts/Compact")

        # 양쪽 페이지 wiki_read 에 관계 줄 표시
        self.assertIn("관계: depends_on -> concepts/compact", bridge.wiki_read("projects/MbtA"))
        self.assertIn("관계: projects/MbtA --depends_on--> concepts/Compact", bridge.wiki_read("concepts/Compact"))

        # replaces 로 종료해도 기존 관계 절이 유지됨
        bridge.wiki_record("projects/MbtA", "60분 유휴 컴팩트", "AppPrefs.kt", replaces="f1")
        text = self._page_text("projects/MbtA")
        self.assertIn("관계: depends_on -> [[concepts/compact]] | 대체: f2", text)

    def test_mcp_wiki_record_with_relation(self):
        ok = bridge.wiki_mcp_handle({
            "jsonrpc": "2.0",
            "id": 10,
            "method": "tools/call",
            "params": {
                "name": "wiki_record",
                "arguments": {
                    "page": "projects/MbtA",
                    "fact": "CI 빌드만 사용",
                    "source": "CLAUDE.md",
                    "relation": {"predicate": "constrained_by", "target": "concepts/ci-build"},
                },
            },
        })
        self.assertFalse(ok["result"].get("isError", False))
        self.assertEqual(len(bridge.wiki_edges("projects/MbtA")), 1)

        err = bridge.wiki_mcp_handle({
            "jsonrpc": "2.0",
            "id": 11,
            "method": "tools/call",
            "params": {
                "name": "wiki_record",
                "arguments": {
                    "page": "projects/MbtA",
                    "fact": "잘못된 관계",
                    "source": "CLAUDE.md",
                    "relation": {"predicate": "invalid_rel", "target": "concepts/ci-build"},
                },
            },
        })
        self.assertTrue(err["result"].get("isError"))


if __name__ == "__main__":
    unittest.main()
