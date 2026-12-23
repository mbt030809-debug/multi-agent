"""위키 커밋·푸시. 푸시는 끝까지 기다려 실제 성공·실패를 돌려준다. force push 는 하지 않는다."""
import os
import shutil
import subprocess
import time

from . import gitmerge

_GIT = ["git", "-c", "safe.directory=*", "-c", "core.fileMode=false", "-c", "core.quotePath=false"]
_ENV = {"GIT_TERMINAL_PROMPT": "0", "GIT_EDITOR": "true", "LC_ALL": "C"}
# 앱이 위키 도구를 기다리는 시간(30초)보다 짧게
PUSH_BUDGET_SECONDS = 25
_UNION_ATTRS = ("log.md merge=union", "index.md merge=union", ".imported-docs merge=union")  # 마지막은 데스크톱의 문서 해시 목록


def run(args, cwd, timeout=30):
    return subprocess.run(_GIT + args, cwd=cwd, capture_output=True, text=True, errors="surrogateescape",
                          timeout=max(1, timeout), env={**os.environ, **_ENV}, stdin=subprocess.DEVNULL)


def _retry(args, cwd, tries=10):
    """index.lock 을 다른 git(사용자 명령 등)이 잡고 있으면 잠깐 기다렸다 다시 함"""
    for _ in range(tries):
        res = run(args, cwd)
        if res.returncode == 0 or "index.lock" not in (res.stderr or ""):
            return res
        time.sleep(0.3)
    return res


def _git_path(root, name):
    return os.path.join(root, run(["rev-parse", "--git-path", name], root).stdout.strip())


def _rebasing(root):
    return any(os.path.isdir(_git_path(root, n)) for n in ("rebase-merge", "rebase-apply"))


def _set_union_attributes(root):
    """저장소 안 파일은 안 건드리고 이 복제본의 info/attributes 에만 적음"""
    path = _git_path(root, "info/attributes")
    try:
        with open(path, "rb") as fh:
            old = fh.read()
    except FileNotFoundError:
        old = b""
    missing = [a for a in _UNION_ATTRS if a.encode() not in old.splitlines()]
    if missing:
        os.makedirs(os.path.dirname(path), exist_ok=True)
        with open(path, "ab") as fh:
            fh.write((b"\n" if old and not old.endswith(b"\n") else b"") + "".join(a + "\n" for a in missing).encode())


def _stage_text(root, stage, path):
    """충돌한 파일의 base(1)·원격(2)·로컬(3) 내용. 없으면 '', UTF-8 이 아니면 None"""
    res = subprocess.run(_GIT + ["show", f":{stage}:{path}"], cwd=root, capture_output=True, timeout=10)
    if res.returncode != 0:
        return ""
    try:
        return res.stdout.decode("utf-8")
    except UnicodeDecodeError:
        return None


def _resolve_conflicts(root, renumbered):
    """충돌한 페이지를 모두 합치면 True"""
    paths = [p for p in run(["diff", "--name-only", "--diff-filter=U", "-z"], root).stdout.split("\0") if p]
    for path in paths:
        if not path.endswith(".md"):
            return False
        base, upstream, local = (_stage_text(root, n, path) for n in (1, 2, 3))
        if base is None or not upstream or not local:
            return False
        merged = gitmerge.merge_page(base, upstream, local)
        if merged is None:
            return False
        with open(os.path.join(root, path), "w", encoding="utf-8", newline="") as fh:
            fh.write(merged[0])
        if _retry(["add", "--", path], root).returncode != 0:
            return False
        renumbered += [f"{path} {old}→{new}" for old, new in merged[1]]
    return True


def _pull_rebase(root, ident, stash, left):
    """(성공, 번호를 바꾼 목록, 이유). 실패하면 rebase 를 되돌려 로컬 커밋을 그대로 둠"""
    renumbered = []
    try:
        res = run(ident + ["pull", "-q", "--rebase"] + stash + ["origin", "HEAD"], root, left())
        for _ in range(100):
            if not _rebasing(root):
                return res.returncode == 0, renumbered, "" if res.returncode == 0 else _reason(res)
            if not _resolve_conflicts(root, renumbered):
                return False, [], "자동으로 합칠 수 없는 충돌"
            res = run(ident + ["rebase", "--continue"], root, left())
            if res.returncode != 0 and _rebasing(root) and not run(["diff", "--name-only", "--diff-filter=U"], root).stdout \
                    and run(["diff", "--cached", "--quiet"], root).returncode == 0:
                res = run(ident + ["rebase", "--skip"], root, left())  # 합쳐 보니 원격에 이미 다 있음
        return False, [], "충돌이 너무 많음"
    except subprocess.TimeoutExpired:
        return False, [], "시간 초과"
    finally:
        if _rebasing(root):
            run(["rebase", "--abort"], root)


def _reason(res):
    """원격 주소(토큰이 있을 수 있음)를 빼고 이유만"""
    err = (res.stderr or "").lower()
    if "rejected" in err or "non-fast-forward" in err or "fetch first" in err:
        return "원격이 거절함"
    if "could not resolve" in err or "unable to access" in err or "could not read" in err:
        return "원격에 연결할 수 없음"
    if "authentication" in err or "permission denied" in err:
        return "인증 실패"
    return "git 오류"


def _push(root, ident):
    deadline = time.monotonic() + PUSH_BUDGET_SECONDS
    left = lambda: deadline - time.monotonic()  # noqa: E731
    try:
        res = run(ident + ["push", "-q", "origin", "HEAD"], root, left())
        if res.returncode == 0:
            return "git 커밋·푸시 성공"
        # 사용자가 stage 해 둔 것이 있으면 autostash 안 함(stage 상태가 풀림). 그때는 pull 이 거절돼 다음에 다시 올림
        stash = ["--autostash"] if run(["diff", "--cached", "--quiet"], root).returncode == 0 else []
        ok, renumbered, reason = _pull_rebase(root, ident, stash, left)
        if ok:
            res = run(ident + ["push", "-q", "origin", "HEAD"], root, left())
            note = f", 원격과 합치며 번호를 바꿈: {', '.join(renumbered)}" if renumbered else ""
            if res.returncode == 0:
                return "git 커밋·푸시 성공" + note
            reason = _reason(res)
            return f"git 커밋, 푸시 실패: {reason}{note}. 기록은 폰에 남음"
        return f"git 커밋, 푸시 실패: {reason}. 기록은 폰에 남음"
    except subprocess.TimeoutExpired:
        return "git 커밋, 푸시 실패: 시간 초과. 기록은 폰에 남음"


def sync(wiki_dir, message, paths_for_root):
    """커밋하고 origin 이 있으면 푸시한 결과 한 줄. 위키 저장소가 아니면 ''."""
    if os.environ.get("MBTA_WIKI_GIT", "1") == "0" or not shutil.which("git"):
        return ""
    try:
        top = run(["rev-parse", "--show-toplevel"], wiki_dir)
        if top.returncode != 0:
            return ""
        root = top.stdout.strip()
        paths = paths_for_root(root)
        if not paths:
            return ""
        if _rebasing(root):
            return "백업 실패: 끝나지 않은 rebase 가 있음"
        ident = []
        if not run(["config", "user.email"], root).stdout.strip():
            ident = ["-c", "user.name=MbtA 위키", "-c", "user.email=mbta-wiki@localhost"]
        _set_union_attributes(root)
        _retry(["add", "-A", "--"] + paths, root)
        done = _retry(ident + ["commit", "-q", "-m", message, "--"] + paths, root)
        if done.returncode != 0:
            dirty = run(["status", "--porcelain", "--"] + paths, root)
            return "백업 실패: git 커밋 실패" if dirty.returncode != 0 or dirty.stdout.strip() else ""
        if run(["remote", "get-url", "origin"], root).returncode != 0:
            return "git 커밋"
        return _push(root, ident)
    except (OSError, subprocess.SubprocessError):
        return "백업 실패: git 실행 오류"
