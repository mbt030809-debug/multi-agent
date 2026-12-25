"""Phase 3 규칙 기반 라우터 표 기반 테스트 (20건 이상) + /wiki/search?mode= HTTP 계약."""
import http.server
import json
import os
import sys
import tempfile
import threading
import unittest
import urllib.parse
import urllib.request

sys.path.insert(0, os.path.dirname(__file__))
from _loader import load_bridge

bridge = load_bridge()
from mbta_wiki import router


class WikiRouterTableTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.old_dir = bridge.WIKI_DIR
        bridge.WIKI_DIR = os.path.join(self.tmp.name, "wiki")

        bridge.wiki_record(
            "projects/MbtA",
            "유휴 자동 컴팩트 기본 55분",
            "AppPrefs.kt",
            relation={"predicate": "depends_on", "target": "concepts/compact"},
        )
        bridge.wiki_record(
            "projects/MbtA",
            "CI 빌드만 사용",
            "CLAUDE.md",
            relation={"predicate": "constrained_by", "target": "concepts/ci-build"},
        )
        bridge.wiki_record("concepts/compact", "55분 유휴 후 헤드리스 압축", "IdleCompactRunner.kt")
        bridge.wiki_record("concepts/ci-build", "GitHub Actions에서만 APK 빌드", "SKILL.md")
        bridge.wiki_record("projects/Solo", "관계 없는 단독 프로젝트 포트 9000", "solo.py")

    def tearDown(self):
        bridge.WIKI_DIR = self.old_dir
        self.tmp.cleanup()

    def test_table_driven_routing_22_cases(self):
        cases = [
            # (query, mode, expected_route)
            # 1) 명시적 mode 오버라이드 (4건)
            ("아무말이나", "wiki", router.ROUTE_WIKI_ONLY),
            ("아무말이나", "ontology", router.ROUTE_ONTOLOGY_WIKI),
            ("MbtA", "rag", router.ROUTE_WIKI_THEN_RAG),
            ("", "auto", router.ROUTE_WIKI_ONLY),
            # 2) ONTOLOGY_WIKI: 관계·원인·의존·제약 키워드 + edge 존재 (8건)
            ("MbtA 의존 관계", "auto", router.ROUTE_ONTOLOGY_WIKI),
            ("MbtA 영향 분석", "auto", router.ROUTE_ONTOLOGY_WIKI),
            ("MbtA 제약 규칙", "auto", router.ROUTE_ONTOLOGY_WIKI),
            ("MbtA 금지 사항", "auto", router.ROUTE_ONTOLOGY_WIKI),
            ("compact 원인", "auto", router.ROUTE_ONTOLOGY_WIKI),
            ("MbtA depends 확인", "auto", router.ROUTE_ONTOLOGY_WIKI),
            ("ci-build constrained", "auto", router.ROUTE_ONTOLOGY_WIKI),
            ("compact 연결", "auto", router.ROUTE_ONTOLOGY_WIKI),
            ("compact 연결된 것", "auto", router.ROUTE_ONTOLOGY_WIKI),
            # "재연결" 은 관계를 묻는 말이 아님
            ("MbtA 자동 재연결", "auto", router.ROUTE_WIKI_ONLY),
            ("MbtA 재연결 원인", "auto", router.ROUTE_ONTOLOGY_WIKI),
            # 3) WIKI_ONLY: 페이지명 또는 위키 정확 일치 (6건)
            ("MbtA", "auto", router.ROUTE_WIKI_ONLY),
            ("55분", "auto", router.ROUTE_WIKI_ONLY),
            ("헤드리스", "auto", router.ROUTE_WIKI_ONLY),
            ("GitHub Actions", "auto", router.ROUTE_WIKI_ONLY),
            ("Solo 포트", "auto", router.ROUTE_WIKI_ONLY),
            # edge가 없는 페이지에 관계 키워드 -> ONTOLOGY가 아니라 WIKI_ONLY로 폴백
            ("Solo 의존", "auto", router.ROUTE_WIKI_ONLY),
            # 4) WIKI_THEN_RAG: 위키 정확 일치 0건 (조사 결합·없는 단어 등) (4건)
            ("컴팩트를", "auto", router.ROUTE_WIKI_THEN_RAG),
            ("헤드리스를", "auto", router.ROUTE_WIKI_THEN_RAG),
            ("완전없는키워드xyz", "auto", router.ROUTE_WIKI_THEN_RAG),
            ("빌드를", "auto", router.ROUTE_WIKI_THEN_RAG),
        ]
        self.assertGreaterEqual(len(cases), 20)
        for query, mode, expected in cases:
            with self.subTest(query=query, mode=mode):
                self.assertEqual(bridge.wiki_route(query, mode=mode), expected)

    def test_routed_search_marks_path_and_includes_edges(self):
        res = bridge.wiki_search_routed("MbtA 의존", mode="auto")
        self.assertEqual(res["route"], router.ROUTE_ONTOLOGY_WIKI)
        self.assertTrue(len(res["edges"]) >= 1)
        self.assertIn("[경로: ONTOLOGY_WIKI]", res["text"])
        self.assertIn("관계:", res["text"])

        rag_res = bridge.wiki_search_routed("컴팩트를", mode="auto")
        self.assertEqual(rag_res["route"], router.ROUTE_WIKI_THEN_RAG)
        self.assertIn("[경로: WIKI_THEN_RAG]", rag_res["text"])
        self.assertTrue(len(rag_res["hits"]) >= 1)


if __name__ == "__main__":
    unittest.main()
