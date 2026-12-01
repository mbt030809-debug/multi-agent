# MbtA 가 Termux 의 RUN_COMMAND 로 실행: 로컬 브릿지(127.0.0.1:8765)가 꺼져 있으면 켜고 주소를 출력.
# 사용: bash -c "<이 파일>" mbta-bridge
# 브릿지 스크립트는 MBTA_BRIDGE_PY, ~/multi-agent/scripts, ~/MbtA/scripts 순으로 찾음.
# 종료 코드: 11 브릿지 스크립트나 python3 를 찾지 못함, 12 바로 종료됨, 13 주소가 응답하지 않음
export PATH="$HOME/.local/bin:${PREFIX:-/usr}/bin:$PATH"
port=${MBTA_BRIDGE_PORT:-8765}
url="http://127.0.0.1:$port"

healthy() {
    if command -v curl >/dev/null 2>&1; then
        curl -s -m 2 "$url/health" 2>/dev/null | grep -q '"status": *"ok"'
    else
        python3 -c "import urllib.request,sys; sys.exit(0 if b'ok' in urllib.request.urlopen('$url/health', timeout=2).read() else 1)" 2>/dev/null
    fi
}

if healthy; then
    printf '%s\n' "$url"
    exit 0
fi

command -v python3 >/dev/null 2>&1 || { echo "python3 를 찾지 못했습니다" >&2; exit 11; }
py=
for candidate in "$MBTA_BRIDGE_PY" "$HOME/multi-agent/scripts/mbta-bridge.py" "$HOME/MbtA/scripts/mbta-bridge.py"; do
    [ -n "$candidate" ] && [ -f "$candidate" ] && { py=$candidate; break; }
done
[ -n "$py" ] || { echo "브릿지 스크립트(mbta-bridge.py)를 찾지 못했습니다" >&2; exit 11; }

if [ -z "$MBTA_NO_WAKE_LOCK" ] && command -v termux-wake-lock >/dev/null 2>&1; then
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
