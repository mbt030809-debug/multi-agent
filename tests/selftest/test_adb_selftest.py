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


def dump_with(tab_mark, sub1_badge="IDLE", active_id="sess_1da", include_fixture=True, clock_offset=0, now=1000):
    sessions = [{"id": "sess_1da", "title": "일반 세션", "badge": "IDLE"}]
    folders = []
    if include_fixture:
        sessions += [
            {"id": "adbtest-", "title": "[ADB-TEST] 메인", "badge": "IDLE"},
            {"id": "adbtest-", "title": "[ADB-TEST] 서브1", "badge": sub1_badge},
            {"id": "adbtest-", "title": "[ADB-TEST] 서브2", "badge": "IDLE"},
        ]
        folders.append({
            "key": st.FIXTURE_FOLDER,
            "mainId": "adbtest-",
            "orch": True,
            "tabMark": tab_mark,
        })
    return {
        "nowMs": now,
        "clockOffsetMs": clock_offset,
        "window": {"kind": "session", "activeSessionId": active_id},
        "sessions": sessions,
        "folders": folders,
    }


class FakeDev:
    """명령 응답과 덤프를 차례로 돌려주는 가짜 기기"""
    def __init__(self, dumps, cmds=None, logs=None, http_code=200):
        self.dumps = list(dumps)
        self.cmds = cmds or {}
        self.logs = logs or []
        self.http_code = http_code
        self.sent = []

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
        return self.http_code


class PureTest(unittest.TestCase):
    def test_adb_devices_목록에서_연결된_기기만_추출한다(self):
        raw = "List of devices attached\n127.0.0.1:33113\tdevice\n192.168.0.2:5555\toffline\nemulator-5554\tunauthorized\n"
        self.assertEqual(st.parse_adb_devices(raw), ["127.0.0.1:33113"])
        self.assertEqual(st.parse_adb_devices("List of devices attached\n"), [])

    def test_logcat_조각을_모아_결과를_복원한다(self):
        payload = json.dumps({"id": "7", "ok": True, "message": "한글"}).encode("utf-8")
        b = base64.b64encode(payload).decode()
        lines = "\n".join(f"12-13 11:00:00.0 1 1 I MbtADebug: OUT {i+1}/3 {b[i*len(b)//3:(i+1)*len(b)//3 if i < 2 else len(b)]}" for i in range(3))
        self.assertEqual(st.parse_logcat_out(lines)["message"], "한글")
        self.assertIsNone(st.parse_logcat_out("MbtADebug: OUT 1/2 abc"))

    def test_크래시_ANR_탐지는_앱만(self):
        crash = "E AndroidRuntime: FATAL EXCEPTION: main\nE AndroidRuntime: Process: com.termux, PID: 1\nE AndroidRuntime: Process: com.other, PID: 2"
        self.assertEqual(len(st.scan_crash(crash, "")), 1)
        self.assertEqual(st.scan_crash("", "E ActivityManager: ANR in com.termux (x)")[0][0], "ANR")
        self.assertEqual(st.scan_crash("", "ANR in com.other"), [])

    def test_사건_파싱(self):
        ev = st.events_of(["10 limit-due main=a", "11 flow x", "12 limit-due main=b"], "limit-due")
        self.assertEqual([e[0] for e in ev], [10, 12])

    def test_fixture_세션은_앞8자가_같아도_제목으로_구분한다(self):
        d = dump_with(["WORKING"], sub1_badge="WORKING")
        self.assertEqual(st.session_of(d, st.FIXTURE_MAIN)["badge"], "IDLE")
        self.assertEqual(st.session_of(d, st.FIXTURE_SUB1)["badge"], "WORKING")
        self.assertEqual(st.session_of(d, st.FIXTURE_SUB2)["badge"], "IDLE")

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
        dev = FakeDev([dump_with([]), dump_with(["WORKING"], sub1_badge="WORKING"), dump_with([])])
        res = st.scenario_working_marks(dev)
        self.assertEqual(set(self.statuses(res)), {"PASS"}, [str(r) for r in res])
        self.assertEqual(dev.sent[-1][0], "fixture-remove")

    def test_작업_중_표시_탭_마크_누락이면_실패(self):
        dev = FakeDev([dump_with([]), dump_with([], sub1_badge="WORKING"), dump_with([])])
        res = st.scenario_working_marks(dev)
        self.assertIn("FAIL", self.statuses(res))

    def test_세션_전환_정리_통과(self):
        dev = FakeDev([
            dump_with([], active_id="sess_1da", include_fixture=False),
            dump_with([], active_id="adbtest-", include_fixture=True),
            dump_with([], active_id="sess_1da", include_fixture=False),
        ])
        res = st.scenario_session_switch(dev)
        self.assertEqual(set(self.statuses(res)), {"PASS"}, [str(r) for r in res])
        self.assertIn(("open-session", st.FIXTURE_SUB1), dev.sent)
        self.assertEqual(dev.sent[-1], ("open-session", "sess_1da"))

    def test_오케_v2_진단_명령_통과(self):
        dev = FakeDev(
            [dump_with([], clock_offset=5000), dump_with([], clock_offset=0)],
            cmds={
                "ping": {"ok": True, "message": "pong"},
                "v2-status": {"ok": True, "message": "엔진 없음"},
                "clock-advance": {"ok": True, "message": "offset=5000"},
                "clock-reset": {"ok": True, "message": "offset=0"},
            },
        )
        res = st.scenario_diag_v2(dev)
        self.assertEqual(set(self.statuses(res)), {"PASS"}, [str(r) for r in res])
        self.assertEqual(dev.sent[-1][0], "clock-reset")

    def test_시작_창_사건이_없으면_건너뜀(self):
        self.assertEqual(self.statuses(st.scenario_startup_window(FakeDev([dump_with([])]))), ["SKIP"])

    def test_시작_창이_세션이면_통과(self):
        dev = FakeDev([dump_with([])], logs=["1 startup-window kind=session session=sess_1da"])
        self.assertEqual(self.statuses(st.scenario_startup_window(dev)), ["PASS"])

    def test_시작_창이_폴더_메인인데_오케_폴더가_없으면_실패(self):
        d = {"folders": []}
        dev = FakeDev([d], logs=["1 startup-window kind=folderMain session=abc"])
        self.assertEqual(self.statuses(st.scenario_startup_window(dev)), ["FAIL"])

    def test_접근성_서버_상태(self):
        self.assertEqual(self.statuses(st.scenario_accessibility(FakeDev([{}], http_code=200))), ["PASS"])
        self.assertEqual(self.statuses(st.scenario_accessibility(FakeDev([{}], http_code=0))), ["SKIP"])
        self.assertEqual(self.statuses(st.scenario_accessibility(FakeDev([{}], http_code=500))), ["FAIL"])


if __name__ == "__main__":
    unittest.main()
