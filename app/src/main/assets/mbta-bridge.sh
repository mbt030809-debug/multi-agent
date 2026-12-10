# MbtA 가 Termux 의 RUN_COMMAND 로 실행: 로컬 브릿지(127.0.0.1:8765)가 꺼져 있으면 켜고 주소를 출력.
# 사용: bash -c "<이 파일>" mbta-bridge
# 브릿지 스크립트는 MBTA_BRIDGE_PY, ~/multi-agent/scripts, ~/MbtA/scripts 순으로 찾음.
# 켜져 있어도 앱이 쓰는 최소 버전보다 낮거나, 디스크의 스크립트(BRIDGE_VERSION)가 떠 있는 것보다 새로우면 끄고 다시 켬.
# 인자 status: 아무것도 바꾸지 않고 "running=<떠 있는 버전> disk=<디스크 스크립트 버전>" 만 출력.
# 인자 restart: 최신이어도 항상 끄고 다시 켬 (설정의 재실행 버튼).
# 종료 코드: 11 브릿지 스크립트나 python3 를 찾지 못함, 12 바로 종료됨, 13 주소가 응답하지 않음
export PATH="$HOME/.local/bin:${PREFIX:-/usr}/bin:$PATH"
port=${MBTA_BRIDGE_PORT:-8765}
url="http://127.0.0.1:$port"

health() {
    if command -v curl >/dev/null 2>&1; then
        curl -s -m 2 "$url/health" 2>/dev/null
    else
        python3 -c "import urllib.request; print(urllib.request.urlopen('$url/health', timeout=2).read().decode())" 2>/dev/null
    fi
}
healthy() { health | grep -q '"status": *"ok"'; }
# 앱이 쓰는 기능(스킬 목록, 초기 세션 ID 저장, ~ 경로 확장, 지식 DB 등)이 있는 브릿지 버전. 낮으면 옛 복사본이 켜져 있는 것
need=9
version=$(health | grep -o '"version": *[0-9]*' | grep -o '[0-9]*$')

command -v python3 >/dev/null 2>&1 || { echo "python3 를 찾지 못했습니다" >&2; exit 11; }
py=
for candidate in "$MBTA_BRIDGE_PY" "$HOME/MbtA/scripts/mbta-bridge.py" "$HOME/multi-agent/scripts/mbta-bridge.py"; do
    [ -n "$candidate" ] && [ -f "$candidate" ] || continue
    # 같은 브릿지가 여러 곳에 복사돼 있을 수 있어 가장 최근에 고친 것을 씀
    if [ -z "$py" ] || [ "$candidate" -nt "$py" ]; then py=$candidate; fi
done
disk_version=
[ -n "$py" ] && disk_version=$(grep -m1 -o '^BRIDGE_VERSION *= *[0-9]*' "$py" 2>/dev/null | grep -o '[0-9]*$')

if [ "$1" = "status" ]; then
    echo "running=${version:-0} disk=${disk_version:-0}"
    exit 0
fi

# 떠 있는 버전이 충분하고 디스크 스크립트보다 낮지 않으면 그대로 둠 (진행 중인 작업을 끊지 않음)
if [ "$1" != "restart" ] && healthy && [ "${version:-0}" -ge "$need" ] && { [ -z "$disk_version" ] || [ "${version:-0}" -ge "$disk_version" ]; }; then
    printf '%s\n' "$url"
    exit 0
fi

[ -n "$py" ] || { echo "브릿지 스크립트(mbta-bridge.py)를 찾지 못했습니다" >&2; exit 11; }

# 옛 브릿지가 포트를 쓰고 있으면 끄고 다시 켬. /health 가 pid 를 알려주면 그 프로세스만, 아니면(옛 버전) 이름으로 찾음
if healthy; then
    old_pid=$(health | grep -o '"pid": *[0-9]*' | grep -o '[0-9]*$')
    if [ -n "$old_pid" ]; then
        kill "$old_pid" 2>/dev/null
    else
        for proc in /proc/[0-9]*; do
            cmd=$({ tr '\0' ' ' < "$proc/cmdline"; } 2>/dev/null)
            case $cmd in "python3 "*mbta-bridge.py*|"python "*mbta-bridge.py*) kill "${proc#/proc/}" 2>/dev/null ;; esac
        done
    fi
    sleep 1
fi

# 기본으로 wake-lock 을 영구 점유하지 않음 (배터리 절감). 필요 시 MBTA_WAKE_LOCK=1 로 활성화
if [ -n "$MBTA_WAKE_LOCK" ] && [ -z "$MBTA_NO_WAKE_LOCK" ] && command -v termux-wake-lock >/dev/null 2>&1; then
    termux-wake-lock >/dev/null 2>&1 &
fi
log="$HOME/mbta-bridge.log"
setsid nohup python3 "$py" >"$log" 2>&1 </dev/null &
pid=$!

waited=0
while [ "$waited" -lt "${MBTA_RC_WAIT:-30}" ]; do
    healthy && { printf '%s\n' "$url"; exit 0; }
    if ! kill -0 "$pid" 2>/dev/null; then
        echo "브릿지가 종료됐습니다:" >&2
        tail -n 5 "$log" >&2
        exit 12
    fi
    sleep 0.5
    waited=$((waited + 1))
done
echo "브릿지가 응답하지 않습니다:" >&2
tail -n 5 "$log" >&2
exit 13
