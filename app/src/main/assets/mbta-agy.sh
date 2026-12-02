# MbtA 가 Termux 의 RUN_COMMAND 로 실행: 작업 폴더에서 Antigravity CLI(agy)를 리모트 모드로 켜고 원격 주소를 출력.
# 사용: bash -c "<이 파일>" mbta-agy start <작업 폴더> <권한 모드>
#       bash -c "<이 파일>" mbta-agy resume <원격 주소> <권한 모드>   (끊긴 세션을 같은 폴더·대화로 다시 켬)
#       bash -c "<이 파일>" mbta-agy alive <원격 주소>                 (그 연결이 아직 켜져 있는지)
# agy 는 다시 켜면 원격 주소가 새로 만들어지므로, 성공하면 새 주소를 출력함 (앱은 세션의 주소를 이것으로 바꿈).
# 대화형이라 script 로 만든 가상 터미널에서 실행.
# 종료 코드: 10 폴더를 열거나 만들 수 없음, 11 agy 없음, 12 바로 종료됨, 13 주소를 못 받음, 14 모르는 권한 모드,
#           17 신뢰하지 않은 폴더, 18 이 폰에서 그 연결의 기록을 찾지 못함, 19 그 대화가 이미 다른 터미널에서 실행 중,
#           20 script 명령이 없음, 21 실행 중이 아님 (alive)
export PATH="$HOME/.local/bin:${PREFIX:-/usr}/bin:$PATH"

action=$1
agy_home="$HOME/.gemini/antigravity-cli"
logs="$agy_home/log"
url_re='https://antigravity\.google\.com/r/[0-9a-f-]+-v2'

strip() { sed -E 's/\x1b\[[0-9;?<>]*[A-Za-z]//g; s/\x1b\][^\x07]*\x07//g' "$1" 2>/dev/null | tr -d '\r'; }
# 원격 주소의 ID(…-v2)가 기록된 agy 실행 로그 중 가장 최근 것
log_of() {
    local id=${1##*/r/}
    [[ $id =~ ^[0-9a-f-]+-v2$ ]] || return 1
    grep -l "remote-control-$id" "$logs"/cli-*.log 2>/dev/null | tail -n 1 | grep .
}
# 그 로그를 열고 있는 agy 프로세스 (켜져 있다는 뜻). agy 가 띄운 자식 프로세스가 같이 열고 있는 것은 세지 않음
holder_of() {
    local f proc
    for proc in /proc/[0-9]*; do
        { tr '\0' ' ' < "$proc/cmdline"; } 2>/dev/null | grep -q 'agy' || continue
        for f in "$proc"/fd/*; do
            [ "$(readlink "$f" 2>/dev/null)" = "$1" ] && { echo "${proc#/proc/}"; return 0; }
        done
    done
    return 1
}

if [ "$action" = alive ]; then
    log=$(log_of "$2") || { echo "기록 없음" >&2; exit 21; }
    holder_of "$log" >/dev/null && { printf '%s\n' "$2"; exit 0; }
    echo "실행 중이 아님" >&2
    exit 21
fi

case $action in start|resume) ;; *) echo "모르는 동작: $action" >&2; exit 14 ;; esac
mode=$3
case $mode in default|acceptEdits|bypassPermissions) ;; *) echo "모르는 권한 모드: $mode" >&2; exit 14 ;; esac
case $mode in
    acceptEdits) mode_flags="--mode accept-edits" ;;
    bypassPermissions) mode_flags="--dangerously-skip-permissions" ;;
    *) mode_flags="" ;;
esac
command -v agy >/dev/null 2>&1 || { echo "agy 명령을 찾지 못했습니다" >&2; exit 11; }
command -v script >/dev/null 2>&1 || { echo "script 명령이 없습니다. Termux 에서 pkg install util-linux 를 실행해 주세요." >&2; exit 20; }

created=
resume_args=
if [ "$action" = start ]; then
    dir=$2
    case $dir in "~") dir=$HOME ;; "~/"*) dir=$HOME/${dir#"~/"} ;; esac
    if [ ! -e "$dir" ] && [ -n "$dir" ]; then
        mkdir -p -- "$dir" 2>/dev/null || { echo "작업 폴더를 만들 수 없습니다: $dir" >&2; exit 10; }
        created=1
    fi
else
    old=$(log_of "$2") || { echo "이 폰에 그 연결의 기록이 없습니다 (다른 컴퓨터에서 켰거나 기록이 지워짐)" >&2; exit 18; }
    holder_of "$old" >/dev/null && { printf '%s\n' "$2"; exit 0; }
    conv=$(grep -aoE 'Starting conversation update stream for [0-9a-f-]+' "$old" | head -n 1 | awk '{print $NF}')
    dir=$(grep -aoE 'workspaceDirs=\[[^] ]+' "$old" | head -n 1 | sed 's/workspaceDirs=\[//')
    [ -n "$conv" ] && [ -n "$dir" ] || { echo "그 연결의 대화·폴더를 기록에서 찾지 못했습니다" >&2; exit 18; }
    resume_args="--resume $conv"
fi
cd -- "$dir" 2>/dev/null || { echo "작업 폴더를 열 수 없습니다: $dir" >&2; exit 10; }
dir=$(pwd -P)

state="$HOME/.cache/mbta-agy"
mkdir -p "$state"
key=$(printf '%s|%s|%s' "$dir" "$mode" "$resume_args" | cksum | cut -d' ' -f1)
log="$state/$key.log"
input="$state/$key.in"
pidfile="$state/$key.pid"

pid=$(cat "$pidfile" 2>/dev/null)
if [ -n "$pid" ] && kill -0 "$pid" 2>/dev/null; then
    # 같은 폴더·모드로 이미 켜 둔 것 (새로 켜지 않음)
    found=$(strip "$log" | grep -aoE "$url_re" | tail -n 1)
    [ -n "$found" ] && { printf '%s\n' "$found"; exit 0; }
else
    # 기본으로 wake-lock 을 영구 점유하지 않음 (배터리 절감). 필요 시 MBTA_WAKE_LOCK=1 로 활성화
    if [ -n "$MBTA_WAKE_LOCK" ] && [ -z "$MBTA_NO_WAKE_LOCK" ] && command -v termux-wake-lock >/dev/null 2>&1; then
        termux-wake-lock >/dev/null 2>&1 &
    fi
    : > "$log"
    rm -f "$input"
    mkfifo -m 600 "$input"
    # 입력용 FIFO 를 읽기·쓰기로 열어 입력이 끝나지 않게 함. 주소가 한 줄에 나오도록 터미널 폭을 넓게 잡음
    TERM=${TERM:-xterm-256color} setsid nohup script -qfec "stty cols 220 rows 40; exec agy $resume_args --remote-control $mode_flags" "$log" <>"$input" >/dev/null 2>&1 &
    pid=$!
    echo "$pid" > "$pidfile"
fi

waited=0
trusted=
while [ "$waited" -lt "${MBTA_RC_WAIT:-90}" ]; do
    text=$(strip "$log")
    found=$(printf '%s\n' "$text" | grep -aoE "$url_re" | tail -n 1)
    if [ -n "$found" ]; then
        printf '%s\n' "$found"
        exit 0
    fi
    if printf '%s' "$text" | grep -aq 'trust the contents of this project'; then
        if [ -n "$created" ] && [ -z "$trusted" ]; then
            # 방금 만든 폴더만 신뢰함 (기본 선택 항목이 '신뢰')
            printf '\r' > "$input"
            trusted=1
        elif [ -z "$created" ]; then
            kill "$pid" 2>/dev/null
            echo "agy 가 아직 신뢰하지 않은 폴더입니다. Termux 에서 그 폴더로 가 agy 를 한 번 실행해 신뢰를 승인한 뒤 다시 시도하세요: $dir" >&2
            exit 17
        fi
    fi
    if ! kill -0 "$pid" 2>/dev/null; then
        echo "agy 가 종료됐습니다:" >&2
        printf '%s\n' "$text" | grep -v '^\s*$' | tail -n 5 >&2
        exit 12
    fi
    sleep 0.5
    waited=$((waited + 1))
done
# 숨은 터미널은 무엇을 기다리는지 볼 수 없으므로 남기지 않음
kill "$pid" 2>/dev/null
echo "원격 주소를 받지 못했습니다:" >&2
strip "$log" | grep -v '^\s*$' | tail -n 5 >&2
exit 13
