"""작업 요청 진단 기록 시험: 같은 세션에 같은 글이 다른 request_id 로 오면 DUP-SUSPECT, 같은 request_id 재시도는 정상(duplicate)"""
import importlib.util
import os
import tempfile
import unittest

ROOT = os.path.join(os.path.dirname(__file__), "..", "..")
spec = importlib.util.spec_from_file_location("mbta_bridge_dl", os.path.join(ROOT, "scripts", "mbta-bridge.py"))
bridge = importlib.util.module_from_spec(spec)
spec.loader.exec_module(bridge)


class DispatchLog(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(ignore_cleanup_errors=True)
        bridge.DISPATCH_LOG = os.path.join(self.tmp.name, "dispatch.log")
        bridge._LAST_PROMPT.clear()

    def tearDown(self):
        self.tmp.cleanup()

    def lines(self):
        with open(bridge.DISPATCH_LOG, encoding="utf-8") as f:
            return f.read().splitlines()

    def test_같은_글이_다른_request_id_로_오면_의심_표시(self):
        wrapped = "[프로젝트 컨텍스트]\n- 작업 경로: ~/x\n\n[사용자 요청]\n중간 사고과정도 업데이트가 안되네"
        bridge.log_dispatch({"prompt": wrapped, "mbta_session_id": "s1", "request_id": "r1"}, 200, {"duplicate": False})
        bridge.log_dispatch({"prompt": wrapped, "mbta_session_id": "s1", "request_id": "r2"}, 200, {"duplicate": False})
        ls = self.lines()
        self.assertNotIn("DUP-SUSPECT", ls[0])
        self.assertIn("DUP-SUSPECT", ls[1])
        self.assertIn("중간 사고과정도", ls[1])

    def test_같은_request_id_재시도와_다른_세션_다른_글은_의심하지_않는다(self):
        bridge.log_dispatch({"prompt": "하나", "mbta_session_id": "s1", "request_id": "r1"}, 200, {"duplicate": False})
        bridge.log_dispatch({"prompt": "하나", "mbta_session_id": "s1", "request_id": "r1"}, 200, {"duplicate": True})
        bridge.log_dispatch({"prompt": "하나", "mbta_session_id": "s2", "request_id": "r3"}, 200, {"duplicate": False})
        bridge.log_dispatch({"prompt": "둘", "mbta_session_id": "s1", "request_id": "r4"}, 200, {"duplicate": False})
        self.assertFalse(any("DUP-SUSPECT" in l for l in self.lines()))
        self.assertIn("duplicate", self.lines()[1])

    def test_작업이_끝나면_END_줄에_시간과_빈_응답_표시가_남는다(self):
        code, info = bridge.register_job("req_end_1", "sess_end")
        bridge.finish_job(info["job_id"], {"status": "done", "response": ""})
        code, info2 = bridge.register_job("req_end_2", "sess_end2")
        bridge.finish_job(info2["job_id"], {"status": "error", "error": "claude failed"})
        ls = [l for l in self.lines() if " END " in l]
        self.assertIn("status=done", ls[0]); self.assertIn("BLANK", ls[0]); self.assertIn("req=req_end_1", ls[0])
        self.assertIn("status=error", ls[1]); self.assertIn("claude failed", ls[1]); self.assertNotIn("BLANK", ls[1])

    def test_취소하면_CANCEL_줄이_남고_뒤늦게_끝나도_결과를_덮지_않는다(self):
        code, info = bridge.register_job("req_c_1", "sess_c")
        bridge.cancel_session_jobs("sess_c")
        bridge.finish_job(info["job_id"], {"status": "done", "response": "늦은 답"})
        text = "\n".join(self.lines())
        self.assertIn("CANCEL sess=sess_c", text)
        self.assertIn("취소된 작업이 뒤늦게 끝남", text)
        self.assertEqual(bridge.JOBS_MAP[info["job_id"]]["status"], "error")


if __name__ == "__main__":
    unittest.main()
