#!/usr/bin/env python3
"""
mbta-ctl — MbtA 앱 내부 무-adb 세션 간 조회 · 보고 · 디버깅 CLI.
앱이 시작할 때 ~/.mbta/ipc.json(0600)에 기록한 로컬 loopback IPC(127.0.0.1)로 통신한다.
"""
import json
import os
import sys
import urllib.error
import urllib.request

IPC_PATH = os.path.expanduser("~/.mbta/ipc.json")


def load_ipc():
    if not os.path.isfile(IPC_PATH):
        sys.stderr.write("MbtA 로컬 IPC 정보(~/.mbta/ipc.json)가 없습니다. MbtA 앱을 실행 중인지 확인하세요.\n")
        sys.exit(2)
    with open(IPC_PATH, "r", encoding="utf-8") as f:
        return json.load(f)


def call_cmd(cmd, a1="", text=""):
    info = load_ipc()
    url = f"http://127.0.0.1:{info['port']}/cmd"
    body = json.dumps({"cmd": cmd, "a1": a1, "text": text}, ensure_ascii=False).encode("utf-8")
    req = urllib.request.Request(
        url,
        data=body,
        method="POST",
        headers={
            "Authorization": f"Bearer {info['token']}",
            "Content-Type": "application/json; charset=utf-8",
        },
    )
    try:
        with urllib.request.urlopen(req, timeout=20) as resp:
            return json.loads(resp.read().decode("utf-8"))
    except urllib.error.URLError as e:
        sys.stderr.write(f"MbtA 로컬 IPC 연결 실패(앱이 꺼져 있거나 재시작 중): {e}\n")
        sys.exit(3)


def print_usage():
    print(
        """사용법: mbta-ctl [--json] <명령> [인자...]

명령:
  ping                         앱 로컬 IPC 연결 확인
  sessions                     전체 세션 목록 · 실행 상태 조회
  read <세션ID|이름> [개수]      대상 세션 최근 메시지 읽기 (기본 10)
  report <세션ID|이름> <내용>    대상 세션 채팅창에 보고 남기기 (AI 재호출 없음)
  send <세션ID|이름> <내용>      대상 세션 AI에게 메시지 전송
  open <세션ID|이름>            대상 세션 화면으로 전환
  dump                         앱 전체 상태 JSON 덤프
  v2-status                    오케 v2 전체 상태 요약
  v2-board [세션ID|이름]        오케 v2 보드 상세 JSON
  pty-status                   실행 중 CLI PTY · 오버레이 · 질문 · 백그라운드 상태
  log [줄수]                   앱 내부 이벤트 로그 조회 (기본 50)
  log-clear                    앱 내부 이벤트 로그 비우기
  web-logs [줄수]              웹·진단 로그 조회 (기본 100)
  crash-log                    최근 크래시 로그 조회"""
    )


def main():
    args = sys.argv[1:]
    raw_json = False
    if "--json" in args:
        raw_json = True
        args = [a for a in args if a != "--json"]
    if not args or args[0] in ("-h", "--help", "help"):
        print_usage()
        return

    sub = args[0]
    cmd_map = {"open": "open-session"}
    cmd = cmd_map.get(sub, sub)

    if cmd in ("report", "send"):
        if len(args) < 3:
            sys.stderr.write(f"사용법: mbta-ctl {sub} <세션ID|이름> <내용>\n")
            sys.exit(1)
        a1 = args[1]
        text = " ".join(args[2:])
    elif cmd == "read":
        if len(args) < 2:
            sys.stderr.write("사용법: mbta-ctl read <세션ID|이름> [개수]\n")
            sys.exit(1)
        a1 = args[1]
        text = args[2] if len(args) >= 3 else "10"
    elif cmd in ("log", "web-logs", "v2-board", "open-session"):
        a1 = args[1] if len(args) >= 2 else ""
        text = " ".join(args[2:]) if len(args) >= 3 else ""
    else:
        a1 = args[1] if len(args) >= 2 else ""
        text = " ".join(args[2:]) if len(args) >= 3 else ""

    res = call_cmd(cmd, a1, text)
    if raw_json:
        print(json.dumps(res, ensure_ascii=False, indent=2))
        sys.exit(0 if res.get("ok") else 1)

    if not res.get("ok"):
        sys.stderr.write(f"오류: {res.get('message', '알 수 없음')}\n")
        sys.exit(1)

    payload = res.get("payload")
    if cmd == "sessions" and isinstance(payload, list):
        for s in payload:
            mark = "*" if s.get("active") else " "
            busy = "RUN" if s.get("sending") else "IDLE"
            err = " ERR" if s.get("lastIsError") else ""
            orch = f" orch={s.get('orchLanes')}" if s.get("orchLanes") or s.get("orchMainBusy") else ""
            print(f"{mark} {s['id'][:12]} | {s['title'] or '(무제)'} | {busy}{err}{orch} | msgs={s['messages']} | {s.get('workDir') or '~'}")
            if s.get("lastPreview"):
                prev = s["lastPreview"].replace("\n", " ")[:100]
                print(f"    [{s.get('lastRole')}] {prev}")
    elif cmd == "read" and isinstance(payload, dict):
        print(f"=== {payload.get('title')} ({payload.get('id')}) [{payload.get('totalMessages')} msgs] ===")
        for m in payload.get("messages", []):
            tag = m.get("role", "?")
            if m.get("agentName"):
                tag += f"/{m['agentName']}"
            if m.get("isError"):
                tag += " ERROR"
            print(f"\n--- [{tag}] {m.get('id')} ---")
            print(m.get("content", ""))
    elif cmd in ("log", "web-logs") and isinstance(payload, list):
        for line in payload:
            print(line)
    elif cmd == "pty-status" and isinstance(payload, list):
        if not payload:
            print("실행 중인 CLI PTY 없음")
        for p in payload:
            flags = []
            if p.get("hasOverlay"):
                flags.append("OVERLAY")
            if p.get("hasQuestion"):
                flags.append("QUESTION")
            if p.get("hasBgTasks"):
                flags.append("BG_TASKS")
            fstr = (" [" + ",".join(flags) + "]") if flags else ""
            print(f"{p['sessionId']} | {p.get('status') or '-'}{fstr}")
            for line in p.get("progressTail", []):
                print(f"    {line}")
    elif payload not in (None, {}):
        print(json.dumps(payload, ensure_ascii=False, indent=2))
    else:
        print(res.get("message", "ok"))


if __name__ == "__main__":
    main()
