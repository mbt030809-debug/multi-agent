"""브리지 extract_json_payload 가 stream-json 출력에서 앞의 훅·init 이벤트가 아니라 마지막 result 줄을 고르는지 시험

실행: python3 -m unittest tests/bridge/test_extract_payload.py
(2026-12-13: 세션 없는 호출(라우터)의 응답에 스트림 전체가 들어가 라우터 JSON 준수율이 0% 였음)
"""
import importlib.util
import json
import os
import unittest

ROOT = os.path.join(os.path.dirname(__file__), "..", "..")
spec = importlib.util.spec_from_file_location("mbta_bridge_payload", os.path.join(ROOT, "scripts", "mbta-bridge.py"))
bridge = importlib.util.module_from_spec(spec)
spec.loader.exec_module(bridge)


def line(**kw):
    return json.dumps(kw, ensure_ascii=False)


class ExtractPayloadTest(unittest.TestCase):
    def test_스트림에서는_마지막_result_줄을_고른다(self):
        out = "\n".join([
            line(type="system", subtype="hook_started"),
            line(type="system", subtype="init", model="claude-haiku-5-5"),
            line(type="assistant", message={"content": []}),
            line(type="rate_limit_event"),
            line(type="result", result='{"route":"chat"}', session_id="s1"),
        ])
        p = bridge.extract_json_payload(out)
        self.assertEqual(p["result"], '{"route":"chat"}')

    def test_result_가_없으면_첫_JSON_줄(self):
        out = line(type="system") + "\n" + line(type="assistant")
        self.assertEqual(bridge.extract_json_payload(out)["type"], "system")

    def test_한_덩어리_JSON_도_읽는다(self):
        self.assertEqual(bridge.extract_json_payload(json.dumps({"result": "x", "session_id": "a"}))["result"], "x")

    def test_JSON_이_없으면_None(self):
        self.assertIsNone(bridge.extract_json_payload("plain text"))


if __name__ == "__main__":
    unittest.main()
