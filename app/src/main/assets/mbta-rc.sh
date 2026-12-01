# MbtA 가 Termux 의 RUN_COMMAND 로 실행: 작업 폴더의 Claude Code 리모트 컨트롤 서버를 켜고 주소를 출력.
# 사용: bash -c "<이 파일>" mbta-rc <작업 폴더> <권한 모드>
# 같은 폴더·권한의 서버가 이미 켜져 있으면 새로 켜지 않음.
# 작업 폴더가 없으면 만들고, 이때 새로 만든 폴더만 Claude Code 의 신뢰 폴더로 기록 (원래 있던 폴더의 신뢰 설정은 바꾸지 않음).
# 종료 코드: 10 폴더를 열거나 만들 수 없음, 16 새 폴더의 신뢰 기록 실패, 17 신뢰하지 않은 폴더, 11 claude 없음, 12 서버가 바로 종료됨, 13 주소를 못 받음, 14 모르는 권한 모드,
#           15 이 폴더를 다른 서버가 쓰는 중 (한 폴더에는 권한 모드가 달라도 서버가 하나만 켜짐)
export PATH="$HOME/.local/bin:${PREFIX:-/usr}/bin:$PATH"

dir=$1
mode=$2
case $mode in default|acceptEdits|bypassPermissions) ;; *) echo "모르는 권한 모드: $mode" >&2; exit 14 ;; esac
case $dir in "~") dir=$HOME ;; "~/"*) dir=$HOME/${dir#"~/"} ;; esac
command -v claude >/dev/null 2>&1 || { echo "claude 명령을 찾지 못했습니다" >&2; exit 11; }
created=
if [ ! -e "$dir" ] && [ -n "$dir" ]; then
    mkdir -p -- "$dir" 2>/dev/null || { echo "작업 폴더를 만들 수 없습니다: $dir" >&2; exit 10; }
    created=1
fi
cd -- "$dir" 2>/dev/null || { echo "작업 폴더를 열 수 없습니다: $dir" >&2; exit 10; }
dir=$(pwd -P)

# 설정 파일을 읽지 못하면 덮어쓰지 않음. 임시 파일에 쓰고 바꿔치기
trust() {
    node -e '
        const fs = require("fs");
        const [file, dir] = process.argv.slice(1);
        let config = {}, target = file, mode = 0o600;
        if (fs.existsSync(file)) {
            target = fs.realpathSync(file);
            mode = fs.statSync(target).mode & 0o777;
            config = JSON.parse(fs.readFileSync(target, "utf8"));
        }
        config.projects = config.projects || {};
        config.projects[dir] = Object.assign({}, config.projects[dir], { hasTrustDialogAccepted: true });
        const temp = target + ".mbta-" + process.pid;
        fs.writeFileSync(temp, JSON.stringify(config, null, 2), { mode });
        fs.renameSync(temp, target);
    ' "${CLAUDE_CONFIG_DIR:-$HOME}/.claude.json" "$1"
}
if [ -n "$created" ] && ! trust "$dir"; then
    cd / && rmdir -- "$dir"
    echo "새 폴더를 Claude 신뢰 폴더로 기록하지 못했습니다: $dir" >&2
    exit 16
fi

state="$HOME/.cache/mbta-rc"
mkdir -p "$state"
key=$(printf '%s|%s' "$dir" "$mode" | cksum | cut -d' ' -f1)
pidfile="$state/$key.pid"
log="$state/$key.log"

running() {
    [ -n "$1" ] && kill -0 "$1" 2>/dev/null && tr '\0' ' ' < "/proc/$1/cmdline" 2>/dev/null | grep -q 'remote-control'
}
url() {
    grep -aoE 'https://claude\.ai/code\?environment=env_[A-Za-z0-9]+' "$log" 2>/dev/null | tail -n 1
}

pid=$(cat "$pidfile" 2>/dev/null)
if ! running "$pid"; then
    if [ -z "$MBTA_NO_WAKE_LOCK" ] && command -v termux-wake-lock >/dev/null 2>&1; then
        termux-wake-lock >/dev/null 2>&1 &
    fi
    : > "$log"
    setsid nohup claude remote-control --name "폰-$(basename -- "$dir")" --permission-mode "$mode" \
        --no-create-session-in-dir </dev/null >"$log" 2>&1 &
    pid=$!
    echo "$pid" > "$pidfile"
fi

waited=0
while [ "$waited" -lt "${MBTA_RC_WAIT:-90}" ]; do
    found=$(url)
    if [ -n "$found" ]; then
        printf '%s\n' "$found"
        exit 0
    fi
    if grep -aq 'already served' "$log" 2>/dev/null; then
        kill "$pid" 2>/dev/null
        echo "이 폴더에는 이미 다른 리모트 서버가 켜져 있습니다 (직접 켰거나 다른 권한 모드). 그 서버를 끈 뒤 다시 시도하세요: $dir" >&2
        exit 15
    fi
    if grep -aq 'Workspace not trusted' "$log" 2>/dev/null; then
        kill "$pid" 2>/dev/null
        echo "Claude 가 아직 신뢰하지 않은 폴더입니다. Termux 에서 그 폴더로 가 claude 를 한 번 실행해 신뢰를 승인한 뒤 다시 시도하세요: $dir" >&2
        exit 17
    fi
    if ! kill -0 "$pid" 2>/dev/null; then
        echo "서버가 종료됐습니다:" >&2
        tail -n 5 "$log" >&2
        exit 12
    fi
    sleep 0.5
    waited=$((waited + 1))
done
echo "서버 주소를 받지 못했습니다:" >&2
tail -n 5 "$log" >&2
exit 13
