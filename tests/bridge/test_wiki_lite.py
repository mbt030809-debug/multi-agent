"""가벼운 위키 시험: 출처 필수, 바뀐 사실은 종료일로 남김, 현재 사실 우선 검색, MCP 서버, claude 인자,
연결·역링크, 앱용 HTTP 경로, git 동기화.

실행: python3 -m unittest discover -s tests/bridge -v
"""
import datetime
import http.server
import importlib.util
import json
import os
import shutil
import stat
import subprocess
import sys
import tempfile
import threading
import time
import unittest
import urllib.error
import urllib.parse
import urllib.request

ROOT = os.path.join(os.path.dirname(__file__), "..", "..")
BRIDGE_PY = os.path.join(ROOT, "scripts", "mbta-bridge.py")
spec = importlib.util.spec_from_file_location("mbta_bridge", BRIDGE_PY)
bridge = importlib.util.module_from_spec(spec)
spec.loader.exec_module(bridge)

TODAY = datetime.date.today().isoformat()

FAKE_CLAUDE = r'''#!%PY%
import json, os, sys
open(os.environ["FAKE_ARGV"], "w").write(json.dumps(sys.argv[1:]))
print(json.dumps({"type": "result", "subtype": "success", "result": "ok", "session_id": "fake-sid", "usage": {}}), flush=True)
'''


class WikiLite(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.old_dir = bridge.WIKI_DIR
        bridge.WIKI_DIR = os.path.join(self.tmp.name, "wiki")

    def tearDown(self):
        bridge.WIKI_DIR = self.old_dir
        self.tmp.cleanup()

    def page(self, name):
        with open(os.path.join(bridge.WIKI_DIR, name + ".md"), encoding="utf-8") as fh:
            return fh.read()

    def test_출처_없으면_기록_안_함(self):
        with self.assertRaises(ValueError):
            bridge.wiki_record("브리지", "포트는 8765", " ")
        self.assertFalse(os.path.exists(os.path.join(bridge.WIKI_DIR, "브리지.md")))

    def test_기록하면_제목과_출처_시작일이_남음(self):
        bridge.wiki_record("브리지", "포트는 8765", "scripts/mbta-bridge.py")
        self.assertEqual(self.page("브리지"), f"# 브리지\n\n- [f1] 포트는 8765 | 출처: scripts/mbta-bridge.py | {TODAY}~\n")

    def test_바뀐_사실은_지우지_않고_종료일과_대체_id(self):
        bridge.wiki_record("브리지", "버전 34", "커밋 8bce545")
        bridge.wiki_record("브리지", "버전 35", "커밋 abc", replaces="f1")
        lines = self.page("브리지").splitlines()
        self.assertIn(f"- [f1] ~~버전 34~~ | 출처: 커밋 8bce545 | {TODAY}~{TODAY} | 대체: f2", lines)
        self.assertIn(f"- [f2] 버전 35 | 출처: 커밋 abc | {TODAY}~", lines)
        with self.assertRaises(ValueError):  # 이미 끝난 사실은 다시 끝낼 수 없음
            bridge.wiki_record("브리지", "버전 36", "커밋 def", replaces="f1")
        with self.assertRaises(ValueError):  # 없는 id
            bridge.wiki_record("브리지", "버전 36", "커밋 def", replaces="f9")

    def test_줄_형식을_깨는_글자는_걷음(self):
        bridge.wiki_record("a", "x | y\n~~z~~", "출처|1")
        self.assertIn(f"- [f1] x / y z | 출처: 출처/1 | {TODAY}~", self.page("a"))
        bridge.wiki_record("a", "다음", "s")
        self.assertIn("[f2] 다음", self.page("a"))  # 걷은 줄도 사실로 읽혀 번호가 이어짐

    def test_사용자가_쓴_다른_줄은_그대로(self):
        os.makedirs(bridge.WIKI_DIR)
        with open(os.path.join(bridge.WIKI_DIR, "메모.md"), "w", encoding="utf-8") as fh:
            fh.write("# 메모\n\n직접 쓴 글 [[브리지]]\n")
        bridge.wiki_record("메모", "새 사실", "대화")
        self.assertTrue(self.page("메모").startswith("# 메모\n\n직접 쓴 글 [[브리지]]\n- [f1] 새 사실"))

    def test_폴더_밖으로_못_나감(self):
        bridge.wiki_record("a/../b", "x", "s")
        self.assertEqual(os.listdir(bridge.WIKI_DIR), ["a .. b.md"])
        for bad in ("", "..", "../../밖", ".hidden", "///"):
            with self.assertRaises(ValueError):
                bridge.wiki_record(bad, "x", "s")

    def test_검색은_현재_사실_먼저(self):
        bridge.wiki_record("브리지", "포트 8000", "옛 문서")
        bridge.wiki_record("브리지", "포트 8765", "코드", replaces="f1")
        bridge.wiki_record("앱", "포트 설정 없음", "코드")
        out = bridge.wiki_search("포트").splitlines()
        self.assertEqual(len(out), 3)
        self.assertIn("~~포트 8000~~", out[-1])
        self.assertEqual(bridge.wiki_search("없는말"), "일치하는 사실이 없습니다")

    def test_읽기와_목록(self):
        self.assertEqual(bridge.wiki_read(), "위키가 비어 있습니다")
        bridge.wiki_record("브리지", "x", "s")
        self.assertIn("[f1] x", bridge.wiki_read("브리지"))
        self.assertEqual(bridge.wiki_read("없음"), "'없음' 페이지가 없습니다. 페이지: 브리지")

    def test_mcp_서버(self):
        env = dict(os.environ, MBTA_WIKI=bridge.WIKI_DIR)
        reqs = [
            {"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {"protocolVersion": "2025-06-18"}},
            {"jsonrpc": "2.0", "method": "notifications/initialized"},
            {"jsonrpc": "2.0", "id": 2, "method": "tools/list"},
            {"jsonrpc": "2.0", "id": 3, "method": "tools/call", "params": {"name": "wiki_record", "arguments": {"page": "p", "fact": "f", "source": ""}}},
            {"jsonrpc": "2.0", "id": 4, "method": "tools/call", "params": {"name": "wiki_record", "arguments": {"page": "p", "fact": "f", "source": "s"}}},
            {"jsonrpc": "2.0", "id": 5, "method": "tools/call", "params": {"name": "wiki_search", "arguments": {"query": "f"}}},
        ]
        p = subprocess.run([sys.executable, BRIDGE_PY, "--wiki-mcp"], input="\n".join(json.dumps(r) for r in reqs) + "\n",
                           capture_output=True, text=True, env=env, timeout=20)
        out = [json.loads(l) for l in p.stdout.splitlines()]
        self.assertEqual([o["id"] for o in out], [1, 2, 3, 4, 5])  # 알림에는 답하지 않음
        self.assertEqual(out[0]["result"]["serverInfo"]["name"], "mbta_wiki")
        self.assertEqual([t["name"] for t in out[1]["result"]["tools"]], ["wiki_search", "wiki_read", "wiki_record"])
        self.assertTrue(out[2]["result"]["isError"])
        self.assertEqual(out[3]["result"]["content"][0]["text"], "p 에 f1 기록")
        self.assertIn("p | [f1] f | 출처: s", out[4]["result"]["content"][0]["text"])


class ClaudeArgs(unittest.TestCase):
    def test_claude_호출에_위키_도구가_항상_붙음(self):
        with tempfile.TemporaryDirectory() as tmp:
            fb = os.path.join(tmp, "bin")
            os.makedirs(fb)
            exe = os.path.join(fb, "claude")
            open(exe, "w").write(FAKE_CLAUDE.replace("%PY%", sys.executable))
            os.chmod(exe, os.stat(exe).st_mode | stat.S_IEXEC)
            argv_log = os.path.join(tmp, "argv.json")
            old_path = os.environ["PATH"]
            os.environ["PATH"] = fb + os.pathsep + old_path
            os.environ["FAKE_ARGV"] = argv_log
            server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), bridge.BridgeHandler)
            threading.Thread(target=server.serve_forever, daemon=True).start()
            try:
                port = server.server_address[1]
                req = urllib.request.Request(f"http://127.0.0.1:{port}/claude", data=json.dumps({"prompt": "hi", "skip_permissions": True}).encode(),
                                             headers={"Content-Type": "application/json"}, method="POST")
                with urllib.request.urlopen(req, timeout=20) as r:
                    self.assertEqual(json.loads(r.read())["response"], "ok")
                with urllib.request.urlopen(f"http://127.0.0.1:{port}/health", timeout=20) as r:
                    self.assertEqual(json.loads(r.read()).get("version"), 38)
            finally:
                server.shutdown()
                server.server_close()
                os.environ["PATH"] = old_path
                os.environ.pop("FAKE_ARGV", None)
            with open(argv_log) as fh:
                argv = json.load(fh)
            cfg = json.loads(argv[argv.index("--mcp-config") + 1])
            self.assertEqual(cfg["mcpServers"]["mbta_wiki"]["args"][-1], "--wiki-mcp")
            i = argv.index("--allowedTools")
            self.assertEqual(argv[i + 1:i + 4], ["mcp__mbta_wiki__wiki_search", "mcp__mbta_wiki__wiki_read", "mcp__mbta_wiki__wiki_record"])
            self.assertEqual(argv[i + 4], "--dangerously-skip-permissions")


class WikiLinksAndRoutes(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.old_dir = bridge.WIKI_DIR
        bridge.WIKI_DIR = os.path.join(self.tmp.name, "wiki")
        os.environ["MBTA_WIKI_GIT"] = "0"

    def tearDown(self):
        os.environ.pop("MBTA_WIKI_GIT", None)
        bridge.WIKI_DIR = self.old_dir
        self.tmp.cleanup()

    def test_링크와_역링크(self):
        bridge.wiki_record("앱", "설정은 [[브리지]] 에 저장, [[위키|별칭]]·[[브리지#포트]] 도 씀", "s")
        bridge.wiki_record("브리지", "포트 8765", "s")
        page = bridge.wiki_page("앱")
        self.assertEqual(page["links"], ["브리지", "위키"])
        self.assertEqual(bridge.wiki_page("브리지")["backlinks"], ["앱"])
        self.assertIn("역링크: 앱", bridge.wiki_read("브리지"))
        self.assertNotIn("역링크", bridge.wiki_read("앱"))

    def test_페이지_줄_나누기와_목록(self):
        bridge.wiki_record("p", "옛것", "s1")
        bridge.wiki_record("p", "새것", "s2", replaces="f1")
        with open(os.path.join(bridge.WIKI_DIR, "p.md"), "a", encoding="utf-8") as fh:
            fh.write("메모 한 줄\n")
        lines = bridge.wiki_page("p")["lines"]
        self.assertEqual(lines[0], {"id": "f1", "text": "옛것", "source": "s1", "start": TODAY, "end": TODAY, "by": "f2"})
        self.assertEqual(lines[1]["end"], "")
        self.assertEqual(lines[2], {"text": "메모 한 줄"})
        self.assertEqual(bridge.wiki_pages(), [{"name": "p", "current": 1, "ended": 1}])
        self.assertIsNone(bridge.wiki_page("없음"))
        self.assertIsNone(bridge.wiki_page("../밖"))

    def test_http_경로(self):
        server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), bridge.BridgeHandler)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        base = f"http://127.0.0.1:{server.server_address[1]}"

        def post(body):
            req = urllib.request.Request(base + "/wiki/record", data=json.dumps(body).encode(),
                                         headers={"Content-Type": "application/json"}, method="POST")
            try:
                with urllib.request.urlopen(req, timeout=20) as r:
                    return r.status, json.loads(r.read())
            except urllib.error.HTTPError as e:
                return e.code, json.loads(e.read())

        def get(path):
            try:
                with urllib.request.urlopen(base + path, timeout=20) as r:
                    return r.status, json.loads(r.read())
            except urllib.error.HTTPError as e:
                return e.code, json.loads(e.read())
        try:
            self.assertEqual(post({"page": "브리지", "fact": "x"})[0], 400)  # 출처 없음
            self.assertEqual(post({"page": "브리지", "fact": "포트 8765", "source": "s"}), (200, {"ok": True, "message": "브리지 에 f1 기록"}))
            self.assertEqual(get("/wiki/pages")[1]["pages"], [{"name": "브리지", "current": 1, "ended": 0}])
            q = urllib.parse.quote("브리지")
            self.assertEqual(get(f"/wiki/page?name={q}")[1]["lines"][0]["text"], "포트 8765")
            self.assertEqual(get("/wiki/page?name=%EC%97%86%EC%9D%8C")[0], 404)
            self.assertEqual(get("/wiki/search?q=8765")[1]["results"], [{"page": "브리지", "line": f"[f1] 포트 8765 | 출처: s | {TODAY}~", "ended": False}])
            g_status, g_body = get("/wiki/graph")
            self.assertEqual(g_status, 200)
            self.assertEqual(g_body["nodes"], [{"id": "브리지", "name": "브리지", "title": "브리지", "group": "root", "degree": 0, "missing": False}])
            self.assertEqual(g_body["edges"], [])
        finally:
            server.shutdown()
            server.server_close()


@unittest.skipUnless(shutil.which("git"), "git 없음")
class WikiGitSync(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.old_dir = bridge.WIKI_DIR
        self.vault = os.path.join(self.tmp.name, "vault")
        bridge.WIKI_DIR = os.path.join(self.vault, "wiki")
        self.wiki = bridge.WIKI_DIR
        os.makedirs(bridge.WIKI_DIR)
        self.old_lock = bridge.WIKI_LOCK_FILE
        bridge.WIKI_LOCK_FILE = os.path.join(self.tmp.name, "wiki.lock")
        self.env = dict(os.environ, GIT_CONFIG_GLOBAL=os.devnull, GIT_CONFIG_NOSYSTEM="1")
        self.saved = {k: os.environ.get(k) for k in ("GIT_CONFIG_GLOBAL", "GIT_CONFIG_NOSYSTEM")}
        os.environ.update(GIT_CONFIG_GLOBAL=os.devnull, GIT_CONFIG_NOSYSTEM="1")

    def tearDown(self):
        for k, v in self.saved.items():
            if v is None:
                os.environ.pop(k, None)
            else:
                os.environ[k] = v
        bridge.WIKI_DIR = self.old_dir
        bridge.WIKI_LOCK_FILE = self.old_lock
        self.tmp.cleanup()

    def git(self, *args, cwd=None):
        return subprocess.run(["git", *args], cwd=cwd or self.vault, capture_output=True, text=True, check=True).stdout

    def test_저장소가_아니면_git_안_건드림(self):
        self.assertEqual(bridge.wiki_record("p", "f", "s"), "p 에 f1 기록")
        self.assertFalse(os.path.exists(os.path.join(self.vault, ".git")))

    def test_위키_폴더가_큰_저장소의_하위면_git_안_건드림(self):
        # 사용자 저장소 전체에 pull --rebase·push 가 걸리면 안 됨 (다른 커밋을 올리거나 브랜치를 rebase)
        remote = os.path.join(self.tmp.name, "remote.git")
        self.git("init", "-q", "--bare", remote, cwd=self.tmp.name)
        self.git("init", "-q", "-b", "main")
        self.git("remote", "add", "origin", remote)
        self.assertEqual(bridge.wiki_record("p", "f", "s"), "p 에 f1 기록")
        self.assertEqual(subprocess.run(["git", "log"], cwd=self.vault, capture_output=True).returncode, 128)  # 커밋 없음
        self.assertNotEqual(subprocess.run(["git", "--git-dir", remote, "rev-parse", "main"], capture_output=True).returncode, 0)

    def test_위키_폴더만_커밋하고_푸시(self):
        remote = os.path.join(self.tmp.name, "remote.git")
        self.git("init", "-q", "--bare", remote, cwd=self.tmp.name)
        self.git("init", "-q", "-b", "main", cwd=self.wiki)
        self.git("remote", "add", "origin", remote, cwd=self.wiki)
        self.assertEqual(bridge.wiki_record("p", "f", "s"), "p 에 f1 기록 (git 커밋·푸시 시작)")
        self.assertEqual(self.git("log", "--format=%s", cwd=self.wiki), "위키: p\n")
        self.assertEqual(self.git("show", "--name-only", "--format=", "HEAD", cwd=self.wiki), "p.md\n")
        for _ in range(100):  # 푸시는 뒤에서 돎
            if subprocess.run(["git", "--git-dir", remote, "rev-parse", "main"], capture_output=True).returncode == 0:
                break
            time.sleep(0.1)
        self.assertEqual(self.git("--git-dir", remote, "log", "--format=%s", "main"), "위키: p\n")

    def test_원격이_앞서_있으면_받아서_얹고_푸시(self):
        remote = os.path.join(self.tmp.name, "remote.git")
        other = os.path.join(self.tmp.name, "other")
        self.git("init", "-q", "--bare", "-b", "main", remote, cwd=self.tmp.name)
        self.git("init", "-q", "-b", "main", cwd=self.wiki)
        self.git("remote", "add", "origin", remote, cwd=self.wiki)
        bridge.wiki_record("p", "f", "s")
        self.wait_remote(remote, 1)
        self.git("clone", "-q", remote, other, cwd=self.tmp.name)  # 다른 기기에서 먼저 올린 것
        with open(os.path.join(other, "README.md"), "w") as fh:
            fh.write("x\n")
        self.git("add", "README.md", cwd=other)
        self.git("-c", "user.name=o", "-c", "user.email=o@x", "commit", "-q", "-m", "다른 기기", cwd=other)
        self.git("push", "-q", "origin", "main", cwd=other)
        bridge.wiki_record("p", "g", "s")
        self.wait_remote(remote, 3)
        self.assertEqual(self.git("--git-dir", remote, "log", "--format=%s", "main"), "위키: p\n다른 기기\n위키: p\n")

    def wait_remote(self, remote, n):
        for _ in range(100):
            r = subprocess.run(["git", "--git-dir", remote, "rev-list", "--count", "main"], capture_output=True, text=True)
            if r.returncode == 0 and int(r.stdout) >= n:
                return
            time.sleep(0.1)

    def test_원격이_없으면_커밋만(self):
        self.git("init", "-q", cwd=self.wiki)
        self.assertEqual(bridge.wiki_record("p", "f", "s"), "p 에 f1 기록 (git 커밋)")

    def test_index_lock_이_잠깐_잡혀_있어도_커밋을_건너뛰지_않음(self):
        self.git("init", "-q", cwd=self.wiki)
        lock = os.path.join(self.wiki, ".git", "index.lock")
        open(lock, "w").close()
        threading.Timer(0.5, os.unlink, [lock]).start()  # 다른 git 이 곧 끝남
        self.assertEqual(bridge.wiki_record("p", "f", "s"), "p 에 f1 기록 (git 커밋)")
        self.assertEqual(self.git("log", "--format=%s", cwd=self.wiki), "위키: p\n")

    def test_여러_프로세스가_동시에_기록해도_사실이_사라지지_않음(self):
        # claude 실행마다 따로 뜨는 --wiki-mcp 프로세스가 같은 페이지에 동시에 씀
        os.environ["MBTA_WIKI_GIT"] = "0"
        env = dict(os.environ, MBTA_WIKI=self.wiki, MBTA_WIKI_LOCK=bridge.WIKI_LOCK_FILE)
        code = ("import importlib.util,sys;s=importlib.util.spec_from_file_location('b',sys.argv[1]);b=importlib.util.module_from_spec(s);"
                "s.loader.exec_module(b);[b.wiki_record('p',f'{sys.argv[2]}-{i}','s') for i in range(15)]")
        try:
            procs = [subprocess.Popen([sys.executable, "-c", code, BRIDGE_PY, str(n)], env=env) for n in range(4)]
            for pr in procs:
                self.assertEqual(pr.wait(60), 0)
        finally:
            os.environ.pop("MBTA_WIKI_GIT", None)
        text = open(os.path.join(self.wiki, "p.md"), encoding="utf-8").read()
        self.assertEqual(len([l for l in text.splitlines() if l.startswith("- [f")]), 60)
        self.assertEqual(sorted(f for f in os.listdir(self.wiki) if f.endswith(".tmp")), [])


class WikiNestedAndMarkdown(unittest.TestCase):
    """카파시 LLM Wiki 구조(하위 폴더 + 일반 마크다운 문서) 연동 시험"""
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.old_dir = bridge.WIKI_DIR
        bridge.WIKI_DIR = os.path.join(self.tmp.name, "llm-wiki", "wiki")
        os.makedirs(os.path.join(bridge.WIKI_DIR, "projects"), exist_ok=True)
        os.makedirs(os.path.join(bridge.WIKI_DIR, "concepts"), exist_ok=True)
        with open(os.path.join(bridge.WIKI_DIR, "index.md"), "w", encoding="utf-8") as fh:
            fh.write("# LLM Wiki Index\n\n- [[MbtA]] — 모바일 앱\n- [[keyboard]] — 키보드\n")
        with open(os.path.join(bridge.WIKI_DIR, "projects", "MbtA.md"), "w", encoding="utf-8") as fh:
            fh.write("# MbtA (모바일 AI 멀티세션 앱)\n\n- **관련 문서**: [[workflow-and-rules]]\n- 브릿지 포트 8765 사용\n")
        with open(os.path.join(bridge.WIKI_DIR, "projects", "keyboard.md"), "w", encoding="utf-8") as fh:
            fh.write("# Keyboard\n\n- 3D 유리효과 둥글기 0.9f\n")
        with open(os.path.join(bridge.WIKI_DIR, "concepts", "workflow-and-rules.md"), "w", encoding="utf-8") as fh:
            fh.write("# 규칙\n\n- 전역지침 요약\n")
        os.environ["MBTA_WIKI_GIT"] = "0"

    def tearDown(self):
        os.environ.pop("MBTA_WIKI_GIT", None)
        bridge.WIKI_DIR = self.old_dir
        self.tmp.cleanup()

    def test_하위폴더_목록_읽기_링크_역링크(self):
        names = [p["name"] for p in bridge.wiki_pages()]
        self.assertEqual(names, ["concepts/workflow-and-rules", "index", "projects/MbtA", "projects/keyboard"])
        # basename([[MbtA]] 링크 클릭)과 상대경로 모두 열림
        p1 = bridge.wiki_page("MbtA")
        p2 = bridge.wiki_page("projects/MbtA")
        self.assertIsNotNone(p1)
        self.assertEqual(p1["name"], "projects/MbtA")
        self.assertEqual(p1, p2)
        self.assertIn("workflow-and-rules", p1["links"])
        self.assertIn("index", p1["backlinks"])
        self.assertIn("역링크: index", bridge.wiki_read("MbtA"))
        # 경로 탈출은 여전히 차단
        self.assertIsNone(bridge.wiki_page("projects/../../etc/passwd"))

    def test_일반_마크다운_검색과_페이지명_검색(self):
        out = bridge.wiki_search("둥글기")
        self.assertIn("projects/keyboard", out)
        self.assertIn("0.9f", out)
        # 본문에 없는 페이지 이름 검색도 페이지를 찾음
        by_name = bridge.wiki_search("workflow-and-rules")
        self.assertIn("concepts/workflow-and-rules", by_name)

    def test_기존_하위폴더_페이지에_사실_기록(self):
        bridge.wiki_record("MbtA", "새 결정", "테스트")
        self.assertFalse(os.path.exists(os.path.join(bridge.WIKI_DIR, "MbtA.md")))
        with open(os.path.join(bridge.WIKI_DIR, "projects", "MbtA.md"), encoding="utf-8") as fh:
            content = fh.read()
        self.assertIn("[f1] 새 결정 | 출처: 테스트", content)

    def test_기본_위키_경로는_llm_wiki_우선(self):
        fake_home = os.path.join(self.tmp.name, "home")
        llm_wiki = os.path.join(fake_home, "storage", "shared", "MbtA-Vault", "llm-wiki", "wiki")
        os.makedirs(llm_wiki)
        old_env = os.environ.pop("MBTA_WIKI", None)
        try:
            self.assertEqual(bridge._default_wiki_dir(home=fake_home), llm_wiki)
            os.environ["MBTA_WIKI"] = "/custom/wiki"
            self.assertEqual(bridge._default_wiki_dir(home=fake_home), "/custom/wiki")
        finally:
            if old_env is not None:
                os.environ["MBTA_WIKI"] = old_env
            else:
                os.environ.pop("MBTA_WIKI", None)

    def test_그래프_생성_하위폴더_미작성_링크(self):
        # 미작성 링크·자기참조·중복 링크 추가
        with open(os.path.join(bridge.WIKI_DIR, "projects", "MbtA.md"), "a", encoding="utf-8") as fh:
            fh.write("- [[MbtA]] 자기참조와 [[미작성문서|별칭]]·[[미작성문서#섹션]] 링크\n")
        with open(os.path.join(bridge.WIKI_DIR, "projects", "keyboard.md"), "a", encoding="utf-8") as fh:
            fh.write("- 관련: [[projects/MbtA]] 및 [[미작성문서]]\n")

        g = bridge.wiki_graph()
        nodes = {n["id"]: n for n in g["nodes"]}
        edges = [(e["source"], e["target"]) for e in g["edges"]]

        # 기존 4개 + 미작성 1개 = 5개 노드
        self.assertEqual(set(nodes.keys()), {
            "index", "projects/MbtA", "projects/keyboard", "concepts/workflow-and-rules", "미작성문서"
        })
        # 그룹·제목·미작성 구분
        self.assertEqual(nodes["index"]["group"], "root")
        self.assertEqual(nodes["index"]["title"], "LLM Wiki Index")
        self.assertFalse(nodes["index"]["missing"])

        self.assertEqual(nodes["projects/MbtA"]["group"], "projects")
        self.assertEqual(nodes["projects/MbtA"]["title"], "MbtA (모바일 AI 멀티세션 앱)")
        self.assertFalse(nodes["projects/MbtA"]["missing"])

        self.assertEqual(nodes["concepts/workflow-and-rules"]["group"], "concepts")
        self.assertEqual(nodes["concepts/workflow-and-rules"]["title"], "규칙")

        self.assertEqual(nodes["미작성문서"]["group"], "missing")
        self.assertTrue(nodes["미작성문서"]["missing"])
        self.assertEqual(nodes["미작성문서"]["degree"], 2)

        # 하위폴더 basename 링크([[MbtA]], [[workflow-and-rules]]) 및 상대경로 링크([[projects/MbtA]]) 모두 정상 해석
        self.assertIn(("index", "projects/MbtA"), edges)
        self.assertIn(("index", "projects/keyboard"), edges)
        self.assertIn(("projects/MbtA", "concepts/workflow-and-rules"), edges)
        self.assertIn(("projects/MbtA", "미작성문서"), edges)
        self.assertIn(("projects/keyboard", "projects/MbtA"), edges)
        self.assertIn(("projects/keyboard", "미작성문서"), edges)
        # 자기참조 제외 및 중복 엣지 제거
        self.assertNotIn(("projects/MbtA", "projects/MbtA"), edges)
        self.assertEqual(len(edges), len(set(edges)))
        # 연결 수(degree): MbtA <-> index, keyboard, workflow-and-rules, 미작성문서 = 4
        self.assertEqual(nodes["projects/MbtA"]["degree"], 4)
        self.assertEqual(nodes["index"]["degree"], 2)
        self.assertEqual(nodes["concepts/workflow-and-rules"]["degree"], 1)

    def test_코드블록과_백틱과_WIKI표식은_링크에서_제외(self):
        log_path = os.path.join(bridge.WIKI_DIR, "log.md")
        with open(log_path, "w", encoding="utf-8") as fh:
            fh.write(
                "# Log\n"
                "- 설명용 `[[링크]]` 백틱 예시\n"
                "- 조회 표식 [[WIKI: 검색어]] 와 [[WIKI+ 페이지 | 사실 | 출처]]\n"
                "```md\n"
                "[[코드안문서]]\n"
                "```\n"
                "- 실제 링크 [[MbtA]]\n"
            )
        with open(log_path, encoding="utf-8") as fh:
            links = bridge._wiki_links(fh.read())
        self.assertEqual(links, ["MbtA"])
        graph = bridge.wiki_graph()
        node_ids = {n["id"] for n in graph["nodes"]}
        self.assertNotIn("링크", node_ids)
        self.assertNotIn("코드안문서", node_ids)

    def test_플랜_파일_HTTP_쓰기와_추가(self):
        from http.server import ThreadingHTTPServer
        srv = ThreadingHTTPServer(("127.0.0.1", 0), bridge.BridgeHandler)
        port = srv.server_address[1]
        t = threading.Thread(target=srv.serve_forever, daemon=True)
        t.start()
        work = tempfile.mkdtemp(prefix="mbta_plan_work_")
        try:
            def post(path, payload):
                req = urllib.request.Request(
                    f"http://127.0.0.1:{port}{path}",
                    data=json.dumps(payload).encode("utf-8"),
                    headers={"Content-Type": "application/json"},
                    method="POST",
                )
                with urllib.request.urlopen(req, timeout=5) as r:
                    return r.status, json.loads(r.read().decode("utf-8"))

            st, body = post("/plan/write", {"workDir": work, "planId": "../evil/p1", "content": "# 플랜\n목표\n"})
            self.assertEqual(st, 200)
            self.assertTrue(body["ok"])
            self.assertTrue(body["path"].startswith(".mbta/plans/"))
            plan_file = os.path.join(work, body["path"])
            self.assertTrue(os.path.isfile(plan_file))

            st2, body2 = post("/plan/append", {"workDir": work, "planId": "../evil/p1", "heading": "평가 통과", "body": "PASS"})
            self.assertEqual(st2, 200)
            self.assertTrue(body2["ok"])
            with open(plan_file, encoding="utf-8") as fh:
                text = fh.read()
            self.assertIn("## 평가 통과\nPASS", text)
        finally:
            srv.shutdown()
            srv.server_close()
            shutil.rmtree(work, ignore_errors=True)

    def test_신규_하위폴더_페이지_생성_및_탈출차단(self):
        msg = bridge.wiki_record("projects/new-app", "초기 스펙 확정", "대화")
        self.assertIn("projects/new-app", msg)
        created = os.path.join(bridge.WIKI_DIR, "projects", "new-app.md")
        self.assertTrue(os.path.isfile(created))
        page = bridge.wiki_page("projects/new-app")
        self.assertIsNotNone(page)
        self.assertEqual(page["name"], "projects/new-app")
        with self.assertRaises(ValueError):
            bridge.wiki_record("../../outside", "x", "s")

    def test_다중단어_검색은_일치점수_우선(self):
        # 사실 줄에는 1단어(MbtA)만 일치, 마크다운 본문에는 3단어(MbtA 브릿지 8765) 모두 일치
        bridge.wiki_record("기타", "MbtA 관련 단편 메모", "대화")
        hits = bridge.wiki_search_hits("MbtA 브릿지 8765", limit=5)
        self.assertTrue(hits)
        self.assertEqual(hits[0][2], "projects/MbtA")
        self.assertIn("8765", hits[0][3])

    def test_기록시_index와_log_자동동기화(self):
        with open(os.path.join(bridge.WIKI_DIR, "log.md"), "w", encoding="utf-8") as fh:
            fh.write("# Log\n")
        bridge.wiki_record("projects/new-mod", "새 모듈 초기 설계", "대화")
        with open(os.path.join(bridge.WIKI_DIR, "index.md"), encoding="utf-8") as fh:
            idx = fh.read()
        with open(os.path.join(bridge.WIKI_DIR, "log.md"), encoding="utf-8") as fh:
            log = fh.read()
        self.assertIn("[[projects/new-mod]]", idx)
        self.assertIn("projects/new-mod.md", log)
        self.assertIn("새 모듈 초기 설계", log)


if __name__ == "__main__":
    unittest.main()
