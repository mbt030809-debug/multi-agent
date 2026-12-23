"""wiki_record 의 비밀값 마스킹, llm-wiki 저장소 git 동기화, index.md 절 삽입, 중복 사실 시험.
임시 폴더·임시 색인 DB·임시 로컬 원격만 씀. 토큰은 전부 가짜."""
import importlib.util
import os
import shutil
import subprocess
import tempfile
import time
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
spec = importlib.util.spec_from_file_location("mbta_wiki_cli_safety", os.path.join(HERE, "..", "..", "scripts", "mbta_wiki_cli.py"))
cli = importlib.util.module_from_spec(spec)
spec.loader.exec_module(cli)

FAKE = "github_pat_" + "FAKE0" * 8
FAKE_GHP = "ghp_" + "Fake1" * 8
INDEX = ("# LLM Wiki Index\n\n## 프로젝트 (`wiki/projects/`)\n- [[MbtA]] — 앱\n\n"
         "## 공통 개념·규칙 (`wiki/concepts/`)\n- [[rules]] — 규칙\n\n## 백업 원본\n- `raw/`\n")


def read(path):
    with open(path, encoding="utf-8") as fh:
        return fh.read()


def write(path, text):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w", encoding="utf-8") as fh:
        fh.write(text)


class Base(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = os.path.join(self.tmp.name, "llm-wiki")
        self.wiki = os.path.join(self.root, "wiki")
        os.makedirs(self.wiki)
        self.saved = cli.WIKI_DIR, cli.WIKI_LOCK_FILE
        cli.WIKI_DIR, cli.WIKI_LOCK_FILE = self.wiki, os.path.join(self.tmp.name, "lock")
        self.env = {k: os.environ.get(k) for k in ("MBTA_WIKI_GIT", "MBTA_WIKI_INDEX")}
        os.environ["MBTA_WIKI_GIT"] = "0"
        os.environ["MBTA_WIKI_INDEX"] = os.path.join(self.tmp.name, "index.db")

    def tearDown(self):
        cli.WIKI_DIR, cli.WIKI_LOCK_FILE = self.saved
        for key, value in self.env.items():
            if value is None:
                os.environ.pop(key, None)
            else:
                os.environ[key] = value
        self.tmp.cleanup()

    def page(self, name):
        return read(os.path.join(self.wiki, name + ".md"))

    def git(self, *args, cwd=None):
        return subprocess.run(["git", "-c", "user.name=t", "-c", "user.email=t@x", *args], cwd=cwd or self.root,
                              capture_output=True, text=True, check=True).stdout


class Redact(Base):
    def test_fact_와_source_의_토큰이_어느_파일에도_남지_않음(self):
        write(os.path.join(self.wiki, "index.md"), INDEX)
        write(os.path.join(self.wiki, "log.md"), "# log\n")
        cli.wiki_record("projects/p", f"토큰은 {FAKE}를 씀", f"대화 {FAKE_GHP}에서")
        cli.wiki_search("토큰")
        cli.wiki_route("토큰")
        cli.wiki_edges()
        for root, _, files in os.walk(self.tmp.name):
            for name in files:
                with open(os.path.join(root, name), "rb") as fh:
                    data = fh.read()
                self.assertNotIn(FAKE.encode(), data, name)
                self.assertNotIn(FAKE_GHP.encode(), data, name)
        self.assertIn("토큰은 [REDACTED]를 씀", self.page("projects/p"))
        self.assertIn("대화 [REDACTED]에서", self.page("projects/p"))

    def test_취소선_표시로_쪼갠_토큰도_마스킹(self):
        cli.wiki_record("p", FAKE[:14] + "~~" + FAKE[14:], "시험")
        self.assertNotIn(FAKE, self.page("p"))

    def test_github_pat_패턴(self):
        for text in (FAKE, f"키{FAKE}입니다", f"({FAKE})"):
            self.assertNotIn(FAKE, cli._wiki_raw.redact_secrets(text))


class SecretNames(Base):
    def files(self):
        return [name for _, _, names in os.walk(self.tmp.name) for name in names]

    def test_페이지_이름의_토큰은_쓰기_전에_거절(self):
        for page in (FAKE_GHP, f"projects/{FAKE_GHP}", f"{FAKE}를", FAKE_GHP[:8] + "~~" + FAKE_GHP[8:]):
            code, body = cli.wiki_post({"page": page, "fact": "사실", "source": "시험"})
            self.assertEqual(400, code, page)
            self.assertNotIn("Fake1", body["error"])
            self.assertNotIn("FAKE0", body["error"])
            self.assertEqual([], self.files())

    def test_관계_대상의_토큰은_쓰기_전에_거절(self):
        for target in (FAKE_GHP, f"[[projects/{FAKE_GHP}]]"):
            relation = {"predicate": "depends_on", "target": target}
            code, body = cli.wiki_post({"page": "p", "fact": "사실", "source": "시험", "relation": relation})
            self.assertEqual(400, code, target)
            self.assertNotIn("Fake1", body["error"])
            self.assertEqual([], self.files())

    def test_MCP_는_오류로_알림(self):
        resp = cli.wiki_mcp_handle({"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": {
            "name": "wiki_record", "arguments": {"page": FAKE_GHP, "fact": "사실", "source": "시험"}}})
        self.assertTrue(resp["result"].get("isError"))
        self.assertNotIn("Fake1", resp["result"]["content"][0]["text"])
        self.assertEqual([], self.files())

    def test_평범한_이름은_받음(self):
        for page in ("projects/MbtA", "concepts/token-budget", "concepts/password 규칙", "projects/desk-booking-service-app",
                     "projects/hf_hub_download", "concepts/xoxo", "concepts/glpat-설명"):
            self.assertEqual(200, cli.wiki_post({"page": page, "fact": "사실", "source": "시험"})[0], page)


class MoreTokens(Base):
    TOKENS = ("glpat-" + "Fake1" * 4, "glpat-" + "Fake1" * 6 + ".01." + "fake1" * 2,
              *(f"xox{k}-1234567890-" + "Fake1" * 3 for k in "abprs"), "hf_" + "Fake1" * 7)

    def test_토큰_뒤에_한글이_붙어도_가림(self):
        for token in self.TOKENS:
            self.assertEqual("키 [REDACTED]를 씀", cli._wiki_raw.redact_secrets(f"키 {token}를 씀"))

    def test_짧은_일반_낱말은_그대로(self):
        for text in ("glpat- 접두어", "glpat-token", "xoxb-로 시작", "xoxo-hugs", "hf_home", "hf_hub_download 함수"):
            self.assertEqual(text, cli._wiki_raw.redact_secrets(text))

    def test_기록에_남지_않음(self):
        for i, token in enumerate(self.TOKENS):
            cli.wiki_record("p", f"{i}번 {token}를", f"{token}에서")
            self.assertNotIn(token, self.page("p"))


class Duplicate(Base):
    def test_같은_현재_사실은_다시_쓰지_않음(self):
        cli.wiki_record("p", "포트 1", "a")
        before = self.page("p")
        self.assertIn("다시 쓰지 않음", cli.wiki_record("p", "포트 1", "b"))
        self.assertEqual(before, self.page("p"))
        self.assertIn("다시 쓰지 않음", cli.wiki_record("p", "포트 1", "b", "f1"))
        self.assertEqual(before, self.page("p"))

    def test_대체된_사실과_같으면_새로_씀(self):
        cli.wiki_record("p", "포트 1", "a")
        cli.wiki_record("p", "포트 2", "a", "f1")
        self.assertIn("f3 기록", cli.wiki_record("p", "포트 1", "a"))

    def test_대체할_내용이_이미_있으면_옛_사실만_끝냄(self):
        cli.wiki_record("p", "옛", "a")
        cli.wiki_record("p", "새", "a")
        self.assertIn("기존 f2 사용", cli.wiki_record("p", "새", "a", "f1"))
        self.assertIn("대체: f2", self.page("p"))
        self.assertEqual(2, self.page("p").count("- [f"))
        with self.assertRaises(ValueError):
            cli.wiki_record("p", "새", "a", "f9")

    def test_관계가_다르면_다른_사실(self):
        cli.wiki_record("p", "x", "a")
        self.assertIn("f2 기록", cli.wiki_record("p", "x", "a", relation={"predicate": next(iter(sorted(cli._wiki_ontology.PREDICATES))), "target": "q"}))


class IndexSection(Base):
    def index(self):
        return read(os.path.join(self.wiki, "index.md"))

    def test_절에_넣음(self):
        write(os.path.join(self.wiki, "index.md"), INDEX)
        cli.wiki_record("projects/new", "새 프로젝트", "a")
        cli.wiki_record("concepts/idea", "새 개념", "a")
        self.assertEqual(INDEX.replace("- [[MbtA]] — 앱\n", "- [[MbtA]] — 앱\n- [[projects/new]] — 새 프로젝트\n")
                         .replace("- [[rules]] — 규칙\n", "- [[rules]] — 규칙\n- [[concepts/idea]] — 새 개념\n"), self.index())

    def test_절이_없으면_끝에_만듦(self):
        write(os.path.join(self.wiki, "index.md"), "# Index")
        cli.wiki_record("projects/a", "가", "s")
        cli.wiki_record("projects/b", "나", "s")
        cli.wiki_record("loose", "다", "s")
        self.assertEqual("# Index\n\n## 프로젝트\n- [[projects/a]] — 가\n- [[projects/b]] — 나\n\n## 기타\n- [[loose]] — 다\n",
                         self.index())


@unittest.skipUnless(shutil.which("git"), "git 없음")
class NestedGit(Base):
    def setUp(self):
        super().setUp()
        os.environ["MBTA_WIKI_GIT"] = "1"
        self.remote = os.path.join(self.tmp.name, "remote.git")
        self.git("init", "-q", "--bare", "-b", "main", self.remote, cwd=self.tmp.name)
        self.git("init", "-q", "-b", "main")
        self.git("remote", "add", "origin", self.remote)
        write(os.path.join(self.root, "SCHEMA.md"), "# LLM Wiki 운영 스키마\n")
        write(os.path.join(self.root, "raw", "note.md"), "원문\n")
        write(os.path.join(self.root, "other.txt"), "사용자 파일\n")

    def wait_remote(self, count):
        for _ in range(100):
            r = subprocess.run(["git", "--git-dir", self.remote, "rev-list", "--count", "main"], capture_output=True, text=True)
            if r.stdout.strip() == str(count):
                return
            time.sleep(0.1)
        self.fail("푸시 안 됨")

    def test_wiki_와_SCHEMA_만_커밋(self):
        self.git("add", "other.txt")
        self.assertIn("git 커밋·푸시 성공", cli.wiki_record("p", "f", "s"))
        self.wait_remote(1)
        self.assertEqual(["SCHEMA.md", "wiki/p.md"], self.git("show", "--name-only", "--format=", "HEAD").split())
        self.assertEqual("A  other.txt\n?? raw/\n", self.git("status", "--porcelain"))

    def test_원격이_앞서고_stage_가_있으면_stage_를_지킴(self):
        cli.wiki_record("p", "f", "s")
        self.wait_remote(1)
        other = os.path.join(self.tmp.name, "other")
        self.git("clone", "-q", self.remote, other, cwd=self.tmp.name)
        write(os.path.join(other, "README.md"), "x\n")
        self.git("add", "README.md", cwd=other)
        self.git("commit", "-q", "-m", "다른 기기", cwd=other)
        self.git("push", "-q", "origin", "main", cwd=other)
        write(os.path.join(self.root, "SCHEMA.md"), "# LLM Wiki\n수정\n")
        write(os.path.join(self.root, "raw", "note.md"), "원문\n")
        self.git("add", "other.txt")
        cli.wiki_record("p", "g", "s")
        time.sleep(2)
        self.assertEqual("A  other.txt\n?? raw/\n", self.git("status", "--porcelain"))

    def test_SCHEMA_가_없거나_다르면_커밋_안_함(self):
        for text in (None, "# DB schema\n"):
            os.unlink(os.path.join(self.root, "SCHEMA.md")) if text is None else write(os.path.join(self.root, "SCHEMA.md"), text)
            self.assertNotIn("git", cli.wiki_record("p", f"f {text}", "s"))
        self.assertEqual("", self.git("rev-list", "--all"))

    def test_llm_wiki_가_더_큰_저장소의_하위면_커밋_안_함(self):
        shutil.rmtree(os.path.join(self.root, ".git"))
        self.git("init", "-q", "-b", "main", cwd=self.tmp.name)
        self.assertNotIn("git", cli.wiki_record("p", "f", "s"))
        self.assertEqual("", self.git("rev-list", "--all", cwd=self.tmp.name))


if __name__ == "__main__":
    unittest.main()
