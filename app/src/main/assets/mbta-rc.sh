# MbtA 가 Termux 의 RUN_COMMAND 로 실행: 작업 폴더의 Claude Code 리모트 컨트롤 서버를 켜고 주소를 출력.
# 사용: bash -c "<이 파일>" mbta-rc <작업 폴더> <권한 모드>
# 이어서 실행: bash -c "<이 파일>" mbta-rc --resume <session_ID>
#   서버가 꺼진 세션을 같은 작업 폴더·대화·권한 모드로 다시 연결하고 세션 주소를 출력.
# 같은 폴더·권한의 서버가 이미 켜져 있으면 새로 켜지 않음.
# 작업 폴더가 없으면 만들고, 이때 새로 만든 폴더만 Claude Code 의 신뢰 폴더로 기록 (원래 있던 폴더의 신뢰 설정은 바꾸지 않음).
# 종료 코드: 10 폴더를 열거나 만들 수 없음, 16 새 폴더의 신뢰 기록 실패, 17 신뢰하지 않은 폴더, 11 claude 없음, 12 서버가 바로 종료됨, 13 주소를 못 받음, 14 모르는 권한 모드,
#           15 이 폴더를 다른 서버가 쓰는 중 (한 폴더에는 권한 모드가 달라도 서버가 하나만 켜짐), 18 이 폰에서 그 세션의 기록을 찾지 못함
export PATH="$HOME/.local/bin:${PREFIX:-/usr}/bin:$PATH"

# Claude Code 가 남긴 기록에서 세션의 작업 폴더와 마지막 권한 모드를 찾아 두 줄로 출력
find_session() {
    node -e '
        const fs = require("fs"), path = require("path");
        const [root, sid] = process.argv.slice(1);
        const cse = "cse_" + sid.slice("session_".length);
        const read = f => { try { return fs.readFileSync(f, "utf8"); } catch (e) { return ""; } };
        const list = d => { try { return fs.readdirSync(d).map(n => path.join(d, n)); } catch (e) { return []; } };
        const json = t => { try { return JSON.parse(t); } catch (e) { return null; } };
        const projects = list(path.join(root, "projects"));
        let dir = "", local = "";
        for (const f of list(path.join(root, "sessions")).filter(f => f.endsWith(".json"))) {
            const s = json(read(f));
            if (s && s.bridgeSessionId === sid && s.cwd) { dir = s.cwd; local = s.sessionId || ""; }
        }
        if (!dir) for (const p of projects) {
            const s = json(read(path.join(p, "bridge-pointer.json")));
            if (s && s.sessionId === sid && s.dir) dir = s.dir;
        }
        const transcripts = projects.flatMap(list).filter(f => f.endsWith(".jsonl"));
        let log = local ? transcripts.find(f => path.basename(f) === local + ".jsonl") : "";
        if (!log) log = transcripts.find(f => read(f).includes("\"bridgeSessionId\":\"" + cse + "\""));
        let mode = "default";
        if (log) for (const line of read(log).split("\n")) {
            const e = json(line);
            if (!e) continue;
            if (e.permissionMode) mode = e.permissionMode;
            if (!dir && e.cwd) dir = e.cwd;
        }
        if (!dir) process.exit(1);
        console.log(dir + "\n" + mode);
    ' "${CLAUDE_CONFIG_DIR:-$HOME/.claude}" "$1"
}

resume=
if [ "$1" = --resume ]; then
    resume=$2
    [[ $resume =~ ^session_[A-Za-z0-9]+$ ]] || { echo "세션 ID 형식이 아닙니다: $resume" >&2; exit 18; }
    found=$(find_session "$resume") || { echo "이 폰의 Termux 에서 이 세션의 기록을 찾지 못했습니다 (다른 컴퓨터에서 만든 세션이거나 기록이 지워짐): $resume" >&2; exit 18; }
    dir=${found%$'\n'*}
    mode=${found##*$'\n'}
    case $mode in default|acceptEdits|bypassPermissions|auto|dontAsk|plan) ;; *) mode=default ;; esac
else
    dir=$1
    mode=$2
fi
[ -n "$resume" ] || case $mode in default|acceptEdits|bypassPermissions) ;; *) echo "모르는 권한 모드: $mode" >&2; exit 14 ;; esac
case $dir in "~") dir=$HOME ;; "~/"*) dir=$HOME/${dir#"~/"} ;; esac
command -v claude >/dev/null 2>&1 || { echo "claude 명령을 찾지 못했습니다" >&2; exit 11; }
created=
if [ -z "$resume" ] && [ ! -e "$dir" ] && [ -n "$dir" ]; then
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
[ -z "$resume" ] || key=$resume
pidfile="$state/$key.pid"
log="$state/$key.log"

running() {
    [ -n "$1" ] && kill -0 "$1" 2>/dev/null && tr '\0' ' ' < "/proc/$1/cmdline" 2>/dev/null | grep -q 'remote-control'
}
url() {
    if [ -n "$resume" ]; then
        grep -aq 'Connected' "$log" 2>/dev/null && printf 'https://claude.ai/code/%s\n' "$resume"
        return
    fi
    grep -aoE 'https://claude\.ai/code\?environment=env_[A-Za-z0-9]+' "$log" 2>/dev/null | tail -n 1
}

# 이 세션을 맡은 작업 프로세스. 서버가 살아 있으면 이미 연결된 것이고, 서버 없이 남은 것은 기록이 엇갈리지 않게 끔
if [ -n "$resume" ]; then
    for proc in /proc/[0-9]*; do
        { tr '\0' ' ' < "$proc/cmdline"; } 2>/dev/null | grep -q -- "--session-id cse_${resume#session_} " || continue
        parent=$(grep -a '^PPid:' "$proc/status" 2>/dev/null | tr -dc '0-9')
        if running "$parent"; then
            printf 'https://claude.ai/code/%s\n' "$resume"
            exit 0
        fi
        kill "${proc#/proc/}" 2>/dev/null
    done
fi

pid=$(cat "$pidfile" 2>/dev/null)
if ! running "$pid"; then
    if [ -z "$MBTA_NO_WAKE_LOCK" ] && command -v termux-wake-lock >/dev/null 2>&1; then
        termux-wake-lock >/dev/null 2>&1 &
    fi
    : > "$log"
    if [ -n "$resume" ]; then
        # --session-id 는 서버를 새로 만드는 옵션(--no-create-session-in-dir 등)과 함께 쓸 수 없음
        args=(--session-id "$resume" --permission-mode "$mode")
    else
        args=(--name "폰-$(basename -- "$dir")" --permission-mode "$mode" --no-create-session-in-dir)
    fi
    setsid nohup claude remote-control "${args[@]}" </dev/null >"$log" 2>&1 &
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
