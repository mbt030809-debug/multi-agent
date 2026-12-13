"""scripts/adb_selftest.py 의 비교·출력 로직을 가짜 덤프 JSON 으로 시험 (기기 없이)

실행: python3 -m unittest discover -s tests/selftest
"""
import base64
import importlib.util
import json
import os
import unittest

ROOT = os.path.join(os.path.dirname(__file__), "..", "..")
spec = importlib.util.spec_from_file_location("adb_selftest", os.path.join(ROOT, "scripts", "adb_selftest.py"))
st = importlib.util.module_from_spec(spec)
spec.loader.exec_module(st)


def dump_with(tab_mark, s2="RUNNING", s1_tasks=2, s3_task=None, sub1_badge="IDLE", now=1000):
    return {
        "nowMs": now,
        "sessions": [{"id": "adbtest-", "badge": sub1_badge}],
        "folders": [{
            "key": st.FIXTURE_FOLDER, "mainId": "adbtest-", "orch": True, "tabMark": tab_mark,
            "flow": {"steps": [
                {"id": "s1", "status": "DONE" if s1_tasks == 1 else "ATTENTION", "tasks": [{}] * s1_tasks},
                {"id": "s2", "status": s2, "tasks": [{}]},
                {"id": "s3", "status": "ATTENTION", "tasks": [s3_task or {"status": "running", "resumeAt": 0}]},
            ]},
        }],
    }


class FakeDev:
    """명령 응답과 덤프를 차례로 돌려주는 가짜 기기"""
    def __init__(self, dumps, cmds=None, logs=None):
        self.dumps, self.cmds, self.logs, self.sent = list(dumps), cmds or {}, logs or [], []

    def cmd(self, name, a1="", text="", timeout=10):
        self.sent.append((name, a1))
        return self.cmds.get(name, {"ok": True, "message": "ok", "payload": None})

    def dump(self):
        return self.dumps.pop(0) if len(self.dumps) > 1 else self.dumps[0]

    def log(self):
        return self.logs

    def adb(self, *a):
        return ""

    def http(self, port, path, headers=None):
        return 401 if headers else 200


class PureTest(unittest.TestCase):
    def test_logcat_조각을_모아_결과를_복원한다(self):
        payload = json.dumps({"id": "7", "ok": True, "message": "한글"}).encode("utf-8")
        b = base64.b64encode(payload).decode()
        lines = "\n".join(f"12-13 11:00:00.0 1 1 I MbtADebug: OUT {i+1}/3 {b[i*len(b)//3:(i+1)*len(b)//3 if i < 2 else len(b)]}" for i in range(3))
        self.assertEqual(st.parse_logcat_out(lines)["message"], "한글")
        self.assertIsNone(st.parse_logcat_out("MbtADebug: OUT 1/2 abc"))

    def test_크래시_ANR_탐지는_앱만(self):
        crash = "E AndroidRuntime: FATAL EXCEPTION: main\nE AndroidRuntime: Process: com.mbta.app, PID: 1\nE AndroidRuntime: Process: com.other, PID: 2"
        self.assertEqual(len(st.scan_crash(crash, "")), 1)
        self.assertEqual(st.scan_crash("", "E ActivityManager: ANR in com.mbta.app (x)")[0][0], "ANR")
        self.assertEqual(st.scan_crash("", "ANR in com.other"), [])

    def test_사건_파싱(self):
        ev = st.events_of(["10 limit-due main=a", "11 flow x", "12 limit-due main=b"], "limit-due")
        self.assertEqual([e[0] for e in ev], [10, 12])

    def test_요약과_종료코드(self):
        line, code = st.summarize([st.ok("a"), st.fail("b"), st.skip("c")])
        self.assertIn("실패 1", line)
        self.assertEqual(code, 1)
        self.assertEqual(st.summarize([st.ok("a")])[1], 0)

    def test_결과_출력_형식(self):
        self.assertTrue(str(st.fail("x", "이유")).startswith("FAIL"))
        self.assertIn("이유", str(st.fail("x", "이유")))


class ScenarioTest(unittest.TestCase):
    def statuses(self, results):
        return [r.status for r in results]

    def test_작업_중_표시_통과(self):
        dev = FakeDev([dump_with(["IDLE"]), dump_with(["WORKING"], sub1_badge="WORKING"), dump_with([])])
        dev.dumps = [dump_with([]), dump_with(["WORKING"], sub1_badge="WORKING"), dump_with([])]
        res = st.scenario_working_marks(dev)
        self.assertEqual(set(self.statuses(res)), {"PASS"}, [str(r) for r in res])
        self.assertEqual(dev.sent[-1][0], "fixture-remove")  # 끝나면 시험 세션을 지움

    def test_작업_중_표시_탭_마크_누락이면_실패(self):
        dev = FakeDev([dump_with([]), dump_with([], sub1_badge="WORKING"), dump_with([])])
        res = st.scenario_working_marks(dev)
        self.assertIn("FAIL", self.statuses(res))

    def test_한도_예약_통과(self):
        task = {"status": "failed", "resumeAt": 5000}
        dev = FakeDev([dump_with([], s3_task=task, now=1000)],
                      cmds={"limit-inject": {"ok": True, "message": "resumeAt=5000", "payload": {"resumeAt": 5000}}},
                      logs=["9 limit-due main=x"])
        res = st.scenario_limit(dev, wait_s=2)
        self.assertNotIn("FAIL", self.statuses(res), [str(r) for r in res])
        names = [c[0] for c in dev.sent]
        self.assertIn("clock-advance", names)
        self.assertEqual(names[-2:], ["clock-reset", "fixture-remove"])

    def test_한도_해석_실패면_바로_실패(self):
        dev = FakeDev([dump_with([])], cmds={"limit-inject": {"ok": False, "message": "리셋 시각을 해석하지 못함", "payload": {"resumeAt": 0}}})
        res = st.scenario_limit(dev, wait_s=1)
        self.assertEqual(self.statuses(res)[0], "FAIL")
        self.assertEqual(dev.sent[-1][0], "fixture-remove")

    def test_낡은_실패_정리(self):
        dev = FakeDev([dump_with([], s1_tasks=2), dump_with([], s1_tasks=1)],
                      cmds={"tidy-run": {"ok": True, "message": "removed=1"}}, logs=["3 tidy-run removed=1"])
        res = st.scenario_tidy(dev)
        self.assertEqual(set(self.statuses(res)), {"PASS"}, [str(r) for r in res])

    def test_시작_창_사건이_없으면_건너뜀(self):
        self.assertEqual(self.statuses(st.scenario_startup_window(FakeDev([dump_with([])]))), ["SKIP"])

    def test_시작_창이_폴더_메인인데_오케_폴더가_없으면_실패(self):
        d = {"folders": []}
        dev = FakeDev([d], logs=["1 startup-window kind=folderMain session=abc"])
        self.assertEqual(self.statuses(st.scenario_startup_window(dev)), ["FAIL"])

    def test_브리지_상태(self):
        self.assertEqual(set(self.statuses(st.scenario_bridge(FakeDev([{}])))), {"PASS"})


if __name__ == "__main__":
    unittest.main()


class RouteProbeJudgeTests(unittest.TestCase):
    """라우터 측정 판정 (기기 없이). 기준: 30건, p95 ≤ 10 s, JSON 준수 90% 이상, 정확도는 참고"""

    def good(self, **over):
        d = {"startedMs": 10_000, "count": 30, "p50Ms": 7800, "p95Ms": 9000, "parseRate": 1.0, "accuracy": 0.8, "rows": []}
        d.update(over)
        return d

    def test_all_good_passes_and_accuracy_is_only_reference(self):
        res = st.judge_route_probe(self.good(), started_ms=10_000)
        self.assertEqual([r.status for r in res], ["PASS", "PASS", "PASS", "SKIP"])

    def test_stale_result_is_not_accepted(self):
        res = st.judge_route_probe(self.good(startedMs=1_000), started_ms=100_000)
        self.assertEqual([r.status for r in res], ["FAIL"])
        self.assertIn("새 결과 없음", res[0].name)

    def test_missing_data_fails(self):
        self.assertEqual(st.judge_route_probe(None, started_ms=0)[0].status, "FAIL")

    def test_wrong_count_fails(self):
        res = st.judge_route_probe(self.good(count=12), started_ms=10_000)
        self.assertEqual(res[0].status, "FAIL")

    def test_p95_over_timeout_fails(self):
        res = st.judge_route_probe(self.good(p95Ms=10_001), started_ms=10_000)
        self.assertEqual(res[1].status, "FAIL")

    def test_low_json_compliance_fails(self):
        res = st.judge_route_probe(self.good(parseRate=0.85), started_ms=10_000)
        self.assertEqual(res[2].status, "FAIL")

    def test_probe_is_opt_in_only(self):
        # 기본 실행(--only 없음)은 SCENARIOS 만 돈다. 라우터 측정(8)은 OPT_SCENARIOS 에만 있어야 함
        self.assertNotIn("8", st.SCENARIOS)
        self.assertIn("8", st.OPT_SCENARIOS)
