#!/usr/bin/env python3
"""MbtA adb 자체 시험 실행기 (앱과 별개 파일, 앱 코드는 이 파일에 의존하지 않음).

앱의 '개발자 · adb 진단'이 켜져 있어야 한다(설정에서 켬). adb 로 방송을 보내 명령을 실행하고,
결과 파일(Android/data/<패키지>/files/adbdiag/result.json)을 읽어 시나리오별 기대값과 비교한다.
앱 재설치·강제 종료·데이터 삭제·화면 입력 주입은 하지 않는다.

사용:
  python3 scripts/adb_selftest.py                  # 모든 시나리오
  python3 scripts/adb_selftest.py --only 2,3       # 일부만
  python3 scripts/adb_selftest.py dump             # 상태 덤프 JSON 출력
  python3 scripts/adb_selftest.py cmd log          # 사건 로그
  python3 scripts/adb_selftest.py cmd send <세션id앞4자> "보낼 글"
  python3 scripts/adb_selftest.py --device 127.0.0.1:37709
"""
import argparse
import base64
import json
import os
import re
import shlex
import subprocess
import sys
import time
import urllib.error
import urllib.request

PKG = "com.termux"
ACTION = "com.mbta.app.debug.CMD"
RESULT = f"/sdcard/Android/data/{PKG}/files/adbdiag/result.json"
ADB_CONNECT = os.path.expanduser("~/.claude/skills/adb-connect/adb_connect.py")
MBTA_CHECK = os.path.expanduser("~/.claude/skills/mbta-phone-check/check.sh")
FIXTURE_MAIN = "adbtest-main"
FIXTURE_SUB1 = "adbtest-sub1"
FIXTURE_SUB2 = "adbtest-sub2"
FIXTURE_FOLDER = "adbdiag-fixture"  # 시험용 폴더 경로 /adbtest/adbdiag-fixture 의 표시 이름
FIXTURE_TITLES = {
    FIXTURE_MAIN: "[ADB-TEST] 메인",
    FIXTURE_SUB1: "[ADB-TEST] 서브1",
    FIXTURE_SUB2: "[ADB-TEST] 서브2",
}


class DiagOff(Exception):
    """장치(수신기)가 꺼져 있음"""


class Result:
    def __init__(self, status, name, detail=""):
        self.status, self.name, self.detail = status, name, detail

    def __str__(self):
        return f"{self.status:<4} {self.name}" + (f" — {self.detail}" if self.detail else "")


def ok(name, detail=""): return Result("PASS", name, detail)
def fail(name, detail=""): return Result("FAIL", name, detail)
def skip(name, detail=""): return Result("SKIP", name, detail)


def check(cond, name, detail_ok="", detail_bad=""):
    return ok(name, detail_ok) if cond else fail(name, detail_bad)


# ---------------------------------------------------------------- 순수 함수 (python 단위 시험 대상)

def parse_adb_devices(text):
    """`adb devices` 출력에서 연결 상태(`device`)인 기기 시리얼 목록을 추출한다."""
    devices = []
    for line in text.splitlines():
        parts = line.strip().split()
        if len(parts) >= 2 and parts[1] == "device":
            devices.append(parts[0])
    return devices


def parse_logcat_out(text):
    """logcat 의 `OUT n/m <base64>` 조각을 모아 마지막 결과 JSON 을 돌려줌. 없으면 None"""
    parts, total, last = {}, 0, None
    for line in text.splitlines():
        m = re.search(r"MbtADebug\s*:\s*OUT (\d+)/(\d+) (\S+)", line)
        if not m:
            continue
        n, t = int(m.group(1)), int(m.group(2))
        if n == 1:
            parts = {}
        parts[n], total = m.group(3), t
        if len(parts) == total:
            try:
                last = json.loads(base64.b64decode("".join(parts[i] for i in range(1, total + 1))).decode("utf-8"))
            except (ValueError, KeyError):
                pass
    return last


def scan_crash(crash_text, main_text, pkg=PKG):
    """크래시 버퍼·전체 로그에서 앱의 FATAL·ANR·네이티브 크래시를 찾아 (종류, 줄) 목록으로"""
    found = []
    for line in crash_text.splitlines():
        if f"Process: {pkg}" in line or f">>> {pkg} <<<" in line:
            found.append(("크래시", line.strip()[:160]))
    for line in main_text.splitlines():
        if f"ANR in {pkg}" in line or ("am_anr" in line and pkg in line):
            found.append(("ANR", line.strip()[:160]))
    return found


def events_of(log_lines, kind):
    """사건 로그 줄 `<ms> <종류> <내용>` 에서 종류가 같은 것들의 (ms, 내용)"""
    out = []
    for line in log_lines:
        parts = line.split(" ", 2)
        if len(parts) >= 2 and parts[1] == kind:
            out.append((int(parts[0]) if parts[0].isdigit() else 0, parts[2] if len(parts) > 2 else ""))
    return out


def folder_of(dump, display):
    return next((f for f in dump.get("folders", []) if f.get("key") == display), None)


def session_of(dump, sid, title=None):
    """덤프 세션 목록에서 세션을 찾는다. fixture 는 앞 8자(`adbtest-`)가 같으므로 제목으로 먼저 구분한다."""
    sessions = dump.get("sessions", [])
    want_title = title or FIXTURE_TITLES.get(sid)
    if want_title:
        by_title = next(
            (s for s in sessions if s.get("title") == want_title and (not sid or s.get("id") == sid[:8])),
            None,
        )
        if by_title is not None:
            return by_title
    return next((s for s in sessions if s.get("id") == sid[:8]), None)


def scenario_startup_window(dev):
    """앱 시작 창: 시작 사건이 기록되어 있으면 세션/폴더 시작 상태를 확인"""
    name = "1 시작 창"
    ev = events_of(dev.log(), "startup-window")
    d = dev.dump()
    if not ev:
        return [skip(name, "시작 사건 없음(진단을 앱 시작 뒤에 켰거나 사건 로그가 비워짐). 앱을 다시 시작하면 확인 가능")]
    detail = ev[-1][1]
    kind = re.search(r"kind=(\w+)", detail)
    kind = kind.group(1) if kind else "?"
    orch = [f for f in d.get("folders", []) if f.get("orch") and not f["mainId"].startswith("adbtest")]
    if kind == "folderMain":
        return [check(bool(orch), f"{name}: 폴더 메인창으로 시작", detail, "folderMain 으로 시작했는데 오케 폴더가 없음")]
    return [ok(f"{name}: 세션 화면으로 시작", detail)]


def scenario_working_marks(dev):
    """서브 응답 중에 탭·세션 작업 중 표시가 켜지고, 끝나면 내려가는지"""
    name = "2 작업 중 표시"
    out = []
    dev.cmd("fixture-create")
    try:
        before = folder_of(dev.dump(), FIXTURE_FOLDER)
        out.append(check(before is not None, f"{name}: 시험 폴더가 덤프에 있음", "", "fixture 폴더 없음"))
        if before is None:
            return out
        out.append(check("WORKING" not in before["tabMark"], f"{name}: 쉴 때 탭 마크에 작업 중 없음", str(before["tabMark"]), str(before["tabMark"])))
        dev.cmd("fixture-working", "on")
        time.sleep(0.5)
        d = dev.dump()
        f = folder_of(d, FIXTURE_FOLDER)
        out.append(check(f is not None and "WORKING" in f["tabMark"], f"{name}: 서브 응답 중 탭 마크 WORKING", str(f and f["tabMark"]), str(f and f["tabMark"])))
        sub = session_of(d, FIXTURE_SUB1)
        out.append(check(sub is not None and sub.get("badge") == "WORKING", f"{name}: 서브1 마크 WORKING", "", str(sub and sub.get("badge"))))
        dev.cmd("fixture-working", "off")
        time.sleep(0.5)
        d2 = dev.dump()
        f2 = folder_of(d2, FIXTURE_FOLDER)
        sub2 = session_of(d2, FIXTURE_SUB1)
        out.append(check(f2 is not None and "WORKING" not in f2["tabMark"], f"{name}: 응답 종료 후 탭 마크 해제", "", str(f2 and f2["tabMark"])))
        out.append(check(sub2 is not None and sub2.get("badge") != "WORKING", f"{name}: 응답 종료 후 서브1 마크 해제", str(sub2 and sub2.get("badge")), str(sub2 and sub2.get("badge"))))
    finally:
        dev.cmd("fixture-working", "off")
        dev.cmd("fixture-remove")
    return out


def scenario_session_switch(dev):
    """임시 세션 생성·전환·삭제 후 원래 활성 세션으로 복귀하는지"""
    name = "3 세션 전환·정리"
    out = []
    before = dev.dump()
    orig_id = (before.get("window") or {}).get("activeSessionId", "")
    dev.cmd("fixture-create")
    try:
        r_open = dev.cmd("open-session", FIXTURE_SUB1)
        out.append(check(r_open.get("ok"), f"{name}: 시험 세션 열기", r_open.get("message", ""), r_open.get("message", "")))
        time.sleep(0.3)
        opened = dev.dump()
        cur_id = (opened.get("window") or {}).get("activeSessionId", "")
        out.append(check(cur_id == FIXTURE_SUB1[:8], f"{name}: 활성 세션이 시험 세션으로 바뀜", cur_id, cur_id))
        r_rm = dev.cmd("fixture-remove")
        out.append(check(r_rm.get("ok"), f"{name}: 시험 세션 삭제", r_rm.get("message", ""), r_rm.get("message", "")))
        time.sleep(0.3)
        after = dev.dump()
        left = [s for s in after.get("sessions", []) if s.get("id", "").startswith("adbtest")]
        after_id = (after.get("window") or {}).get("activeSessionId", "")
        out.append(check(not left, f"{name}: 삭제 뒤 시험 세션 잔존 없음", "0개", f"{len(left)}개 남음"))
        out.append(check(not after_id.startswith("adbtest"), f"{name}: 삭제 뒤 활성 세션 복귀", after_id, after_id))
    finally:
        dev.cmd("fixture-remove")
        if orig_id and len(orig_id) >= 4 and not orig_id.startswith("adbtest"):
            dev.cmd("open-session", orig_id)
    return out


def scenario_diag_v2(dev):
    """진단 명령(ping·v2-status·시계 오프셋)이 정상 응답하는지"""
    name = "4 오케 v2·진단 명령"
    out = []
    r_ping = dev.cmd("ping")
    out.append(check(r_ping.get("ok") and r_ping.get("message") == "pong", f"{name}: ping 응답", r_ping.get("message", ""), str(r_ping)))
    r_v2 = dev.cmd("v2-status")
    out.append(check(r_v2.get("ok"), f"{name}: v2-status 조회", r_v2.get("message", "")[:80], str(r_v2)))
    try:
        r_adv = dev.cmd("clock-advance", "5000")
        out.append(check(r_adv.get("ok"), f"{name}: 시계 앞당기기", r_adv.get("message", ""), str(r_adv)))
        d_adv = dev.dump()
        out.append(check(d_adv.get("clockOffsetMs", 0) >= 5000, f"{name}: 덤프에 시계 오프셋 반영", str(d_adv.get("clockOffsetMs")), str(d_adv.get("clockOffsetMs"))))
        r_rst = dev.cmd("clock-reset")
        out.append(check(r_rst.get("ok"), f"{name}: 시계 초기화", r_rst.get("message", ""), str(r_rst)))
        d_rst = dev.dump()
        out.append(check(d_rst.get("clockOffsetMs", -1) == 0, f"{name}: 시계 오프셋 0 복귀", "0", str(d_rst.get("clockOffsetMs"))))
    finally:
        dev.cmd("clock-reset")
    return out


def scenario_crash(dev):
    """크래시·ANR 점검"""
    name = "5 크래시·ANR"
    crash = dev.adb("logcat", "-d", "-b", "crash")
    main = dev.adb("logcat", "-d", "-b", "main,system", "-s", "ActivityManager:E") + dev.adb("logcat", "-d", "-b", "events", "-s", "am_anr")
    found = scan_crash(crash, main)
    return [check(not found, f"{name}: 앱 크래시·ANR 없음", "", "; ".join(f"{k}: {l}" for k, l in found[:3]))]


def scenario_accessibility(dev):
    """접근성 서버(127.0.0.1:8766) 상태 확인. 꺼져 있으면 건너뜀"""
    name = "6 접근성 서버"
    code = dev.http(8766, "/")
    if code == 0:
        return [skip(f"{name}: 접근성 8766", "접근성 서비스가 꺼져 있음")]
    return [check(code == 200, f"{name}: 접근성 8766", str(code), str(code))]


def scenario_screen(dev):
    """(--allow-screen) 현재 화면을 읽기만 함: 앱이 앞에 있는지. 입력 주입은 하지 않음"""
    tmp = "/data/local/tmp/mbta_selftest_ui.xml"
    dev.adb("shell", f"uiautomator dump {tmp} >/dev/null 2>&1")
    xml = dev.adb("exec-out", "cat", tmp)
    dev.adb("shell", f"rm -f {tmp}")
    front = f'package="{PKG}"' in xml
    return [ok("7 화면 읽기: 앱이 앞에 있음") if front else skip("7 화면 읽기", "앱이 앞에 없음(다른 앱이 보이는 중)")]


SCENARIOS = {
    "1": scenario_startup_window,
    "2": scenario_working_marks,
    "3": scenario_session_switch,
    "4": scenario_diag_v2,
    "5": scenario_crash,
    "6": scenario_accessibility,
}


def summarize(results):
    n = {"PASS": 0, "FAIL": 0, "SKIP": 0}
    for r in results:
        n[r.status] += 1
    return f"통과 {n['PASS']} / 실패 {n['FAIL']} / 건너뜀 {n['SKIP']}", (1 if n["FAIL"] else 0)


# ---------------------------------------------------------------- 기기 입출력

class Device:
    def __init__(self, serial):
        self.serial = serial

    def adb(self, *args, timeout=30):
        r = subprocess.run(["adb", "-s", self.serial, *args], capture_output=True, text=True, timeout=timeout)
        return r.stdout + r.stderr

    def _read_result(self):
        raw = self.adb("exec-out", "cat", RESULT)
        try:
            return json.loads(raw)
        except ValueError:
            return None

    def cmd(self, name, a1="", text="", timeout=10):
        rid = f"{int(time.time() * 1000)}"
        parts = ["am", "broadcast", "-a", ACTION, "-p", PKG, "--es", "cmd", name, "--es", "id", rid]
        if a1:
            parts += ["--es", "a1", a1]
        if text:
            parts += ["--es", "b64", base64.b64encode(text.encode("utf-8")).decode()]
        out = self.adb("shell", " ".join(shlex.quote(p) for p in parts))
        if "result=0" in out and "data=" not in out:
            raise DiagOff("꺼져 있음, 설정에서 켜세요 (설정 → 개발자 · adb 진단)")
        end = time.time() + timeout
        while time.time() < end:
            res = self._read_result() or parse_logcat_out(self.adb("logcat", "-d", "-s", "MbtADebug:I"))
            if res and res.get("id") == rid:
                return res
            time.sleep(0.3)
        raise RuntimeError(f"결과를 읽지 못함 (명령 {name})")

    def dump(self):
        r = self.cmd("dump")
        if not r.get("ok"):
            raise RuntimeError(r.get("message"))
        return r["payload"]

    def log(self):
        return self.cmd("log").get("payload", [])

    def http(self, port, path, headers=None):
        req = urllib.request.Request(f"http://127.0.0.1:{port}{path}", headers=headers or {})
        try:
            with urllib.request.urlopen(req, timeout=4) as r:
                return r.status
        except urllib.error.HTTPError as e:
            return e.code
        except OSError:
            return 0


def _connected_devices():
    try:
        r = subprocess.run(["adb", "devices"], capture_output=True, text=True, timeout=10)
    except OSError:
        return []
    return parse_adb_devices(r.stdout)


def connect(serial):
    if serial:
        return serial
    if os.environ.get("ANDROID_SERIAL"):
        return os.environ["ANDROID_SERIAL"]
    devs = _connected_devices()
    if devs:
        return devs[0]
    if os.path.exists(ADB_CONNECT):
        r = subprocess.run([sys.executable, "-I", ADB_CONNECT], capture_output=True, text=True, timeout=180)
        if r.returncode == 0 and r.stdout.strip():
            return r.stdout.strip().splitlines()[-1]
    if os.path.exists(MBTA_CHECK):
        subprocess.run(["bash", MBTA_CHECK], capture_output=True, text=True, timeout=60)
        devs = _connected_devices()
        if devs:
            return devs[0]
    sys.exit("adb 연결된 기기가 없음. --device <시리얼> 또는 ANDROID_SERIAL 로 지정하세요")


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("mode", nargs="?", default="all", help="all | dump | cmd")
    ap.add_argument("rest", nargs="*")
    ap.add_argument("--device")
    ap.add_argument("--only", help="실행할 시나리오 번호(쉼표)")
    ap.add_argument("--allow-screen", action="store_true", help="화면을 쓰는 확인(현재 화면 uiautomator dump)을 켬. 사용자 허락 필요")
    a = ap.parse_args(argv)
    dev = Device(connect(a.device))
    try:
        if a.mode == "dump":
            print(json.dumps(dev.dump(), ensure_ascii=False, indent=2))
            return 0
        if a.mode == "cmd":
            if not a.rest:
                sys.exit("cmd <이름> [인자] [글]")
            r = dev.cmd(a.rest[0], a.rest[1] if len(a.rest) > 1 else "", " ".join(a.rest[2:]))
            print(json.dumps(r, ensure_ascii=False, indent=2))
            return 0 if r.get("ok") else 1
        if a.allow_screen:
            print("⚠ 이 옵션은 폰 화면을 읽습니다(입력 주입은 하지 않음). 사용자가 허락했는지 확인하세요. 계속하려면 yes 입력:")
            if not sys.stdin.isatty() or input().strip() != "yes":
                sys.exit("허락 확인 없음, 중단")
        keys = a.only.split(",") if a.only else list(SCENARIOS)
        results = []
        for k in keys:
            fn = SCENARIOS.get(k.strip())
            if fn is None:
                sys.exit(f"알 수 없는 시나리오 {k}")
            results += fn(dev)
        if a.allow_screen:
            results += scenario_screen(dev)
        for r in results:
            print(r)
        line, code = summarize(results)
        print(line)
        return code
    except DiagOff as e:
        print(e)
        return 3


if __name__ == "__main__":
    sys.exit(main())
