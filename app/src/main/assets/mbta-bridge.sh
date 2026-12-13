# MbtA 가 Termux 의 RUN_COMMAND 로 실행: 로컬 브릿지(127.0.0.1:8765)가 꺼져 있으면 켜고 주소를 출력.
# 사용: bash -c "<이 파일>" mbta-bridge
# 브릿지 스크립트는 MBTA_BRIDGE_PY, ~/multi-agent/scripts, ~/MbtA/scripts 순으로 찾음.
# 켜져 있어도 앱이 쓰는 최소 버전보다 낮거나, 디스크의 스크립트(BRIDGE_VERSION)가 떠 있는 것보다 새로우면 끄고 다시 켬.
# 인자 status: 아무것도 바꾸지 않고 "running=<떠 있는 버전> disk=<디스크 스크립트 버전>" 만 출력.
# 인자 restart: 최신이어도 항상 끄고 다시 켬 (설정의 재실행 버튼).
# 인자 update: 브릿지 스크립트가 든 git 저장소를 원격 main 으로 받고(main 이 아니면 main 으로 바꿈, 원래 브랜치는 그대로 둠),
#   브릿지 스크립트가 바뀌었으면 다시 켬. 새 브릿지가 켜지지 않으면 받기 전 상태로 되돌리고 옛 브릿지를 다시 켬.
#   추적 중인 파일에 로컬 변경이 있으면 아무것도 바꾸지 않음. 결과는 "update: ..." 한 줄로 출력.
# 종료 코드: 11 브릿지 스크립트나 python3 를 찾지 못함, 12 바로 종료됨, 13 주소가 응답하지 않음,
#   14 git 이 없거나 저장소가 아님, 15 로컬 변경·main 이 갈라져 받지 않음, 16 원격을 받지 못함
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

rollback_to=
if [ "$1" = "update" ]; then
    [ -n "$py" ] || { echo "브릿지 스크립트(mbta-bridge.py)를 찾지 못했습니다" >&2; exit 11; }
    command -v git >/dev/null 2>&1 || { echo "git 이 없습니다. Termux 에서 pkg install git 후 다시 누르세요" >&2; exit 14; }
    repo=$(git -C "${py%/*}" rev-parse --show-toplevel 2>/dev/null) || { echo "$py 가 git 저장소 안에 있지 않습니다" >&2; exit 14; }
    g() { git -C "$repo" "$@"; }
    if [ -n "$(g status --porcelain --untracked-files=no)" ]; then
        echo "$repo 에 로컬 변경이 있어 받지 않았습니다. 정리한 뒤 다시 누르세요:" >&2
        g status --short --untracked-files=no | head -n 5 >&2
        exit 15
    fi
    g fetch -q origin main || { echo "원격 main 을 받지 못했습니다 (인터넷·origin 확인)" >&2; exit 16; }
    old_head=$(g rev-parse HEAD)
    old_ref=$(g symbolic-ref -q --short HEAD || echo "$old_head")
    if [ "$old_ref" != main ]; then
        if g rev-parse -q --verify refs/heads/main >/dev/null; then g checkout -q main; else g checkout -q -b main --track origin/main; fi \
            || { echo "main 으로 바꾸지 못했습니다" >&2; exit 15; }
    fi
    if ! g merge -q --ff-only origin/main; then
        [ "$old_ref" = main ] || g checkout -q "$old_ref"
        echo "로컬 main 이 원격과 갈라져 받지 않았습니다 ($repo)" >&2
        exit 15
    fi
    rel=${py#"$repo"/}
    old_version=${disk_version:-0}
    disk_version=$(grep -m1 -o '^BRIDGE_VERSION *= *[0-9]*' "$py" 2>/dev/null | grep -o '[0-9]*$')
    from=""
    [ "$old_ref" = main ] || from=" (브랜치 $old_ref → main)"
    if [ -f "$py" ] && g diff --quiet "$old_head" HEAD -- "$rel"; then
        echo "update: 브릿지 v${disk_version:-0} 이 최신입니다$from"
    else
        echo "update: 브릿지 v$old_version → v${disk_version:-0}$from"
        rollback_to=$old_ref
        set -- restart
    fi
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
start_bridge() {
    setsid nohup python3 "$py" >"$log" 2>&1 </dev/null &
    pid=$!
    waited=0
    while [ "$waited" -lt "${MBTA_RC_WAIT:-30}" ]; do
        healthy && return 0
        if ! kill -0 "$pid" 2>/dev/null; then
            echo "브릿지가 종료됐습니다:" >&2
            tail -n 5 "$log" >&2
            return 12
        fi
        sleep 0.5
        waited=$((waited + 1))
    done
    echo "브릿지가 응답하지 않습니다:" >&2
    tail -n 5 "$log" >&2
    return 13
}
start_bridge
code=$?
if [ "$code" -ne 0 ] && [ -n "$rollback_to" ]; then
    # 받은 브릿지가 켜지지 않음: 받기 전 상태로 되돌리고 옛 브릿지를 다시 켬
    kill "$pid" 2>/dev/null
    sleep 1
    if [ "$rollback_to" = main ]; then g reset -q --keep "$old_head"; else g checkout -q "$rollback_to"; fi
    if start_bridge; then
        echo "새 브릿지가 켜지지 않아 이전 버전으로 되돌렸습니다" >&2
    else
        echo "새 브릿지가 켜지지 않아 이전 버전으로 되돌렸지만 이전 버전도 켜지지 않았습니다" >&2
    fi
    exit "$code"
fi
[ "$code" -eq 0 ] && printf '%s\n' "$url"
exit "$code"
