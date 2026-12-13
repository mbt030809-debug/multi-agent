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
  python3 scripts/adb_selftest.py --device 192.168.0.5:37709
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

PKG = "com.mbta.app"
ACTION = "com.mbta.app.debug.CMD"
RESULT = f"/sdcard/Android/data/{PKG}/files/adbdiag/result.json"
ADB_CONNECT = os.path.expanduser("~/.claude/skills/adb-connect/adb_connect.py")
FIXTURE_MAIN = "adbtest-main"
FIXTURE_SUB1 = "adbtest-sub1"
FIXTURE_SUB2 = "adbtest-sub2"
FIXTURE_FOLDER = "adbdiag-fixture"  # 시험용 폴더 경로 /adbtest/adbdiag-fixture 의 표시 이름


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
        if f"ANR in {pkg}" in line or f"am_anr" in line and pkg in line:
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


def step_of(folder, step_id):
    return next((s for s in ((folder or {}).get("flow") or {}).get("steps", []) if s["id"] == step_id), None)


def session_of(dump, sid8):
    return next((s for s in dump.get("sessions", []) if s["id"] == sid8[:8]), None)


def scenario_working_marks(dev):
    """서브 응답 중에 폴더 탭 마크가 작업 중이고 흐름도 단계가 진행인지"""
    name = "2 작업 중 표시"
    out = []
    dev.cmd("fixture-create")
    try:
        before = folder_of(dev.dump(), FIXTURE_FOLDER)
        out.append(check(before is not None, f"{name}: 시험 폴더가 덤프에 있음", "", "fixture 폴더 없음"))
        if before is None:
            return out
        # 쉬는 상태: s2(진행 기록) 은 RUNNING, 탭 마크에 WORKING 은 없어야 함 (응답 중인 서브가 없음)
        out.append(check("WORKING" not in before["tabMark"], f"{name}: 쉴 때 탭 마크에 작업 중 없음", str(before["tabMark"]), str(before["tabMark"])))
        dev.cmd("fixture-working", "on")
        time.sleep(0.5)
        d = dev.dump()
        f = folder_of(d, FIXTURE_FOLDER)
        out.append(check("WORKING" in f["tabMark"], f"{name}: 서브 응답 중 탭 마크 WORKING", str(f["tabMark"]), str(f["tabMark"])))
        s2 = step_of(f, "s2")
        out.append(check(s2 and s2["status"] == "RUNNING", f"{name}: 흐름도 s2 단계 진행", "RUNNING", str(s2 and s2["status"])))
        sub = session_of(d, FIXTURE_SUB1)
        out.append(check(sub and sub["badge"] == "WORKING", f"{name}: 서브1 마크 WORKING", "", str(sub and sub["badge"])))
        dev.cmd("fixture-working", "off")
        time.sleep(0.5)
        f2 = folder_of(dev.dump(), FIXTURE_FOLDER)
        out.append(check("WORKING" not in f2["tabMark"], f"{name}: 응답이 끝나면 작업 중 마크가 내려감", "", str(f2["tabMark"])))
    finally:
        dev.cmd("fixture-working", "off")
        dev.cmd("fixture-remove")
    return out


def scenario_limit(dev, wait_s=14):
    """한도 문구 주입 → resumeAt 예약 → 시계 앞당김 → 재개 시각 도달"""
    name = "3 한도 자동 재개"
    out = []
    dev.cmd("fixture-create")
    try:
        dev.cmd("log-clear")
        r = dev.cmd("limit-inject", FIXTURE_SUB2, "5-hour limit reached ∙ resets 8:10am (UTC)")
        out.append(check(r.get("ok"), f"{name}: 한도 문구 해석·예약", r.get("message", ""), r.get("message", "")))
        if not r.get("ok"):
            return out
        at = r["payload"]["resumeAt"]
        d = dev.dump()
        f = folder_of(d, FIXTURE_FOLDER)
        s3 = step_of(f, "s3")
        task = s3["tasks"][-1] if s3 else {}
        out.append(check(task.get("status") == "failed" and task.get("resumeAt") == at, f"{name}: 단계 s3 실패 + resumeAt 예약", str(at), str(task)))
        out.append(check(at > d["nowMs"], f"{name}: 예약 시각이 미래", "", f"resumeAt={at} now={d['nowMs']}"))
        dev.cmd("clock-advance", str(at - d["nowMs"] + 1000))
        due = []
        end = time.time() + wait_s
        while time.time() < end and not due:
            time.sleep(1)
            due = events_of(dev.log(), "limit-due")
        out.append(check(bool(due), f"{name}: 시계 앞당긴 뒤 재개 시각 도달 사건", f"{len(due)}번", "limit-due 사건 없음(주기 점검 4초)"))
        out.append(skip(f"{name}: 실제 재개 1회 전송", "시험 세션에는 실제 AI 연결이 없어 재전송하지 않음(limit-resume 사건은 실제 연결 세션에서만)"))
    finally:
        dev.cmd("clock-reset")
        dev.cmd("fixture-remove")
    return out


def scenario_tidy(dev):
    """낡은 실패 기록 정리"""
    name = "4 낡은 실패 정리"
    out = []
    dev.cmd("fixture-create")
    try:
        f = folder_of(dev.dump(), FIXTURE_FOLDER)
        s1 = step_of(f, "s1")
        out.append(check(s1 and len(s1["tasks"]) == 2, f"{name}: 정리 전 s1 기록 2개(실패+완료)", "", str(s1 and len(s1["tasks"]))))
        r = dev.cmd("tidy-run")
        out.append(check(r.get("ok") and "removed=" in r.get("message", "") and int(r["message"].split("=")[1]) >= 1, f"{name}: 정리 실행", r.get("message", ""), r.get("message", "")))
        s1 = step_of(folder_of(dev.dump(), FIXTURE_FOLDER), "s1")
        out.append(check(s1 and len(s1["tasks"]) == 1 and s1["status"] == "DONE", f"{name}: 정리 뒤 s1 기록 1개·완료", "", str(s1)))
        out.append(check(bool(events_of(dev.log(), "tidy-run")), f"{name}: tidy-run 사건", "", "사건 없음"))
    finally:
        dev.cmd("fixture-remove")
    return out


def scenario_startup_window(dev):
    """앱 시작 창: 시작 사건이 folderMain 이면 덤프에 오케 폴더가 있어야 함"""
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
    return [ok(f"{name}: 세션 화면으로 시작", detail + (" (오케 폴더가 있었다면 저장된 선택이 서브가 아니었음)" if orch else ""))]


def scenario_crash(dev):
    """크래시·ANR 점검"""
    name = "5 크래시·ANR"
    crash = dev.adb("logcat", "-d", "-b", "crash")
    main = dev.adb("logcat", "-d", "-b", "main,system", "-s", "ActivityManager:E") + dev.adb("logcat", "-d", "-b", "events", "-s", "am_anr")
    found = scan_crash(crash, main)
    return [check(not found, f"{name}: 앱 크래시·ANR 없음", "", "; ".join(f"{k}: {l}" for k, l in found[:3]))]


def scenario_bridge(dev):
    """브리지·접근성 서버 상태"""
    name = "6 브리지·접근성"
    out = []
    for label, port, path in (("브리지 8765", 8765, "/health"), ("접근성 8766", 8766, "/")):
        code = dev.http(port, path)
        out.append(check(code == 200, f"{name}: {label}", str(code), str(code)))
    bad = dev.http(8765, "/health", {"Origin": "http://evil.example"})
    out.append(check(bad in (401, 403), f"{name}: 다른 Origin 요청 거부", str(bad), str(bad)))
    return out


def scenario_screen(dev):
    """(--allow-screen) 현재 화면을 읽기만 함: 앱이 앞에 있는지. 입력 주입은 하지 않음"""
    xml = dev.adb("exec-out", "uiautomator", "dump", "/dev/tty")
    front = f'package="{PKG}"' in xml
    return [ok("7 화면 읽기: 앱이 앞에 있음") if front else skip("7 화면 읽기", "앱이 앞에 없음(다른 앱이 보이는 중)")]


PROBE_RESULT = f"/sdcard/Android/data/{PKG}/files/adbdiag/route_probe.json"
PROBE_TIMEOUT_MS = 10_000  # ROUTER_TIMEOUT_MS 와 같아야 함 (orch/v2/Router.kt)


def judge_route_probe(data, started_ms):
    """라우터 측정 결과 판정 (순수 함수). 기준: 30건 모두, p95 ≤ 제한 시간, JSON 준수 90% 이상.
    정확도는 참고값(기준 아님) 이라 건너뜀으로 표시한다."""
    name = "8 라우터 측정"
    if not data or data.get("startedMs", 0) < started_ms - 5000:
        return [fail(f"{name}: 새 결과 없음", "route_probe.json 이 이번 실행 것이 아님")]
    out = []
    count = data.get("count", 0)
    out.append(check(count == 30, f"{name}: 예문 30건", str(count), f"{count}건"))
    p95 = data.get("p95Ms", 0)
    out.append(check(p95 <= PROBE_TIMEOUT_MS, f"{name}: p95 ≤ 제한 시간",
                     f"p50 {data.get('p50Ms')} ms · p95 {p95} ms", f"p95 {p95} ms"))
    pr = data.get("parseRate", 0.0)
    out.append(check(pr >= 0.9, f"{name}: JSON 준수 90% 이상", f"{pr:.0%}", f"{pr:.0%}"))
    out.append(skip(f"{name}: 정확도(참고값)", f"{data.get('accuracy', 0.0):.0%} — 기준 아님"))
    return out


def scenario_route_probe(dev, wait_s=600):
    """라우터 측정: 예문 30건을 브리지 라우터(haiku)로 보내고 결과 파일을 읽음.
    실제 AI 호출이 나가므로 기본 실행에 넣지 않음. --only 8 로만 실행하고, 사용자 허락 뒤에만 쓴다."""
    name = "8 라우터 측정"
    started = int(time.time() * 1000)
    r = dev.cmd("route_probe")
    if not r.get("ok"):
        return [fail(name, f"route_probe 시작 실패: {r.get('message', r)}")]
    end = time.time() + wait_s
    while time.time() < end:
        try:
            data = json.loads(dev.adb("exec-out", "cat", PROBE_RESULT))
        except ValueError:
            data = None
        if data and data.get("startedMs", 0) >= started - 5000:
            return judge_route_probe(data, started)
        time.sleep(5)
    return [fail(name, f"{wait_s} 초 안에 결과 없음")]


OPT_SCENARIOS = {"8": scenario_route_probe}  # 기본 실행에 안 들어감 (--only 8)
SCENARIOS = {
    "1": scenario_startup_window, "2": scenario_working_marks, "3": scenario_limit,
    "4": scenario_tidy, "5": scenario_crash, "6": scenario_bridge,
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


def connect(serial):
    if serial:
        return serial
    if os.environ.get("ANDROID_SERIAL"):
        return os.environ["ANDROID_SERIAL"]
    r = subprocess.run([sys.executable, "-I", ADB_CONNECT], capture_output=True, text=True, timeout=180)
    if r.returncode != 0:
        sys.exit(f"adb 연결 실패(종료코드 {r.returncode}): {r.stdout.strip() or r.stderr.strip()}")
    return r.stdout.strip().splitlines()[-1]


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
            fn = SCENARIOS.get(k.strip()) or OPT_SCENARIOS.get(k.strip())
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
