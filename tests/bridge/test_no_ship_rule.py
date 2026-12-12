"""오케 서브 규칙(NO_SHIP_RULE): 커밋·빌드 금지와 [결과] 줄의 뜻이 앱의 서브 지시문과 같은 말인지."""
import importlib.util
import os
import re
import unittest

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "../.."))
_spec = importlib.util.spec_from_file_location("mbta_bridge_no_ship_test", os.path.join(ROOT, "scripts/mbta-bridge.py"))
bridge = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(bridge)

KT = os.path.join(ROOT, "app/src/main/java/com/mbta/app/orch/FolderOrchestrator.kt")


class NoShipRuleTests(unittest.TestCase):
    def test_결과_줄_뜻이_들어_있다(self):
        rule = bridge.NO_SHIP_RULE
        self.assertIn("이 환경에서 확인할 수 없는 것(Kotlin 컴파일·CI·폰 확인)은 막힘으로 쓰지 말고", rule)
        self.assertIn(bridge.VERDICT_MEANING, rule)
        self.assertIn("[결과] 완료|막힘|실패", rule)
        self.assertIn("오케 서브 규칙", rule)  # 기존 규칙 유지
        self.assertIn("git commit", rule)

    def test_앱_지시문의_상수와_같은_문장이다(self):
        kt = open(KT, encoding="utf-8").read()
        m = re.search(r'internal const val VERDICT_MEANING = "([^"]*)"', kt)
        self.assertIsNotNone(m)
        self.assertEqual(m.group(1), bridge.VERDICT_MEANING)


if __name__ == "__main__":
    unittest.main()
