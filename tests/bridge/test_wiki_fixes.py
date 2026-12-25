"""UTF-8 아닌 페이지, 두 기기 동기화 충돌, 원문 보존, 원문 검색 연결 시험.
임시 폴더·임시 색인·임시 bare 원격만 씀. 토큰은 전부 가짜."""
import importlib.util
import os
import subprocess
import sys
import tempfile
import time
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
SCRIPT = os.path.join(HERE, "..", "..", "scripts", "mbta_wiki_cli.py")
spec = importlib.util.spec_from_file_location("mbta_wiki_cli_fixes", SCRIPT)
cli = importlib.util.module_from_spec(spec)
spec.loader.exec_module(cli)

FAKE = "ghp_" + "Fake1" * 8
CP949 = "# 깨진\n- 한글 본문 zebra\n".encode("cp949")
ENV = ("MBTA_WIKI_GIT", "MBTA_WIKI_INDEX", "MBTA_WIKI_RAW")


def write(path, text):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "wb") as fh:
        fh.write(text if isinstance(text, bytes) else text.encode("utf-8"))


def read(path):
    with open(path, encoding="utf-8") as fh:
        return fh.read()


class Base(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = os.path.join(self.tmp.name, "llm-wiki")
        self.wiki = os.path.join(self.root, "wiki")
        self.raw = os.path.join(self.root, "raw")
        os.makedirs(self.wiki)
        self.saved = cli.WIKI_DIR, cli.WIKI_LOCK_FILE
        cli.WIKI_DIR, cli.WIKI_LOCK_FILE = self.wiki, os.path.join(self.tmp.name, "lock")
        self.env = {k: os.environ.get(k) for k in ENV}
        os.environ["MBTA_WIKI_GIT"] = "0"
        os.environ["MBTA_WIKI_INDEX"] = os.path.join(self.tmp.name, "index.db")
        os.environ["MBTA_WIKI_RAW"] = self.raw

    def tearDown(self):
        cli.WIKI_DIR, cli.WIKI_LOCK_FILE = self.saved
        for key, value in self.env.items():
            if value is None:
                os.environ.pop(key, None)
            else:
                os.environ[key] = value
        self.tmp.cleanup()

    def call(self, name, **args):
        msg = {"id": 1, "method": "tools/call", "params": {"name": name, "arguments": args}}
        return cli.wiki_mcp_handle(msg)["result"]["content"][0]["text"]


class NonUtf8(Base):
    def setUp(self):
        super().setUp()
        cli.wiki_record("good", "apple 사실", "s")
        write(os.path.join(self.wiki, "broken.md"), CP949)

    def test_검색_목록_읽기가_계속_되고_문제_파일을_알림(self):
        found = cli.wiki_search("apple")
        self.assertIn("good | ", found)
        self.assertIn("broken.md", found)
        self.assertIn("apple", cli.wiki_read("good"))
        self.assertIn("broken.md", cli.wiki_read("broken"))
        self.assertIn("zebra", cli.wiki_read("broken"))
        pages = {p["name"]: p for p in cli.wiki_get("/wiki/pages")[1]["pages"]}
        self.assertTrue(pages["broken"]["broken"])
        self.assertEqual(1, pages["good"]["current"])
        self.assertEqual(200, cli.wiki_get("/wiki/graph")[0])
        self.assertEqual(200, cli.wiki_get("/wiki/page?name=broken")[0])
        cli.wiki_edges()

    def test_깨진_페이지에는_쓰지_않음(self):
        with self.assertRaisesRegex(ValueError, "broken.md"):
            cli.wiki_record("broken", "f", "s")
        with open(os.path.join(self.wiki, "broken.md"), "rb") as fh:
            self.assertEqual(CP949, fh.read())

    def test_깨진_log_와_index_는_그대로_두고_알림(self):
        for name in ("index.md", "log.md"):
            write(os.path.join(self.wiki, name), CP949)
        message = cli.wiki_record("new", "f", "s")
        self.assertIn("index.md", message)
        self.assertIn("log.md", message)
        for name in ("index.md", "log.md"):
            with open(os.path.join(self.wiki, name), "rb") as fh:
                self.assertEqual(CP949, fh.read())


class TwoDevices(Base):
    """bare 원격 + 복제본 둘. phone 은 이 코드로, other 는 다른 기기."""

    def setUp(self):
        super().setUp()
        os.environ["MBTA_WIKI_GIT"] = "1"
        self.remote = os.path.join(self.tmp.name, "remote.git")
        self.git("init", "-q", "--bare", "-b", "main", self.remote, cwd=self.tmp.name)
        write(os.path.join(self.wiki, "log.md"), "# log\n")
        write(os.path.join(self.wiki, "index.md"), "# Index\n\n## 프로젝트\n")
        write(os.path.join(self.wiki, "projects", "app.md"), "# projects/app\n\n- [f1] 옛 값 | 출처: s | 2026-01-01~\n")
        self.git("init", "-q", "-b", "main")
        self.git("add", "-A")
        self.git("commit", "-q", "-m", "init")
        self.git("remote", "add", "origin", self.remote)
        self.git("push", "-q", "origin", "main")
        self.other = os.path.join(self.tmp.name, "other")
        self.git("clone", "-q", self.remote, self.other, cwd=self.tmp.name)

    def git(self, *args, cwd=None):
        return subprocess.run(["git", "-c", "user.name=t", "-c", "user.email=t@x", *args], cwd=cwd or self.wiki,
                              capture_output=True, text=True, check=True).stdout

    def other_writes(self, files):
        for name, edit in files.items():
            path = os.path.join(self.other, name)
            old = read(path) if os.path.exists(path) else ""
            write(path, edit(old))
        self.git("add", "-A", cwd=self.other)
        self.git("commit", "-q", "-m", "other", cwd=self.other)
        self.git("push", "-q", "origin", "main", cwd=self.other)

    def remote_file(self, name):
        return self.git("--git-dir", self.remote, "show", f"main:{name}")

    def wait(self):
        time.sleep(1.5)  # 예전 코드는 뒤에서 푸시함

    def assert_clean(self):
        for name in ("rebase-merge", "rebase-apply"):
            self.assertFalse(os.path.isdir(os.path.join(self.wiki, ".git", name)))

    def test_양쪽_기록이_모두_남고_다음_동기화도_됨(self):
        self.other_writes({
            "log.md": lambda t: t + "- other log\n",
            "index.md": lambda t: t + "- [[other]] — o\n",
            "projects/app.md": lambda t: t + "- [f2] 다른 기기 사실 | 출처: o | 2026-01-02~\n",
        })
        message = cli.wiki_record("projects/app", "폰 새 값", "p", "f1")
        self.assertIn("푸시 성공", message)
        self.assertIn("f2→f3", message)
        page = self.remote_file("projects/app.md")
        self.assertIn("- [f2] 다른 기기 사실", page)
        self.assertIn("- [f3] 폰 새 값", page)
        self.assertRegex(page, r"\[f1\] ~~옛 값~~ .*대체: f3")
        log = self.remote_file("log.md")
        self.assertIn("other log", log)
        self.assertIn("폰 새 값", log)
        self.assertIn("[[other]]", self.remote_file("index.md"))
        self.assert_clean()
        self.other = os.path.join(self.tmp.name, "other2")
        self.git("clone", "-q", self.remote, self.other, cwd=self.tmp.name)
        self.other_writes({"log.md": lambda t: t + "- other 2\n"})
        self.assertIn("푸시 성공", cli.wiki_record("projects/app", "또 하나", "p"))

    def test_양쪽이_같은_새_페이지를_만들어도_합침(self):
        self.other_writes({"projects/new.md": lambda t: "# projects/new\n\n- [f1] 다른 기기 | 출처: o | 2026-01-02~\n"})
        self.assertIn("푸시 성공", cli.wiki_record("projects/new", "폰", "p"))
        page = self.remote_file("projects/new.md")
        self.assertIn("- [f1] 다른 기기", page)
        self.assertIn("- [f2] 폰", page)

    def test_합칠_수_없으면_rebase_를_남기지_않고_로컬_커밋_보존(self):
        self.other_writes({"projects/app.md": lambda t: t.replace("옛 값 |", "원격이 고친 값 |")})
        message = cli.wiki_record("projects/app", "폰 새 값", "p", "f1")
        self.assertIn("푸시 실패", message)
        self.wait()
        self.assert_clean()
        self.assertIn("폰 새 값", self.git("show", "HEAD:projects/app.md"))
        self.assertNotIn("폰 새 값", self.remote_file("projects/app.md"))
        self.assertIn("원격이 고친 값", self.remote_file("projects/app.md"))
        self.assertIn("실패", cli.wiki_get("/wiki/pages")[1]["sync"])

    def test_imported_docs_를_양쪽이_더해도_합침(self):
        self.other_writes({".imported-docs": lambda t: t + "aaa\n"})
        write(os.path.join(self.wiki, ".imported-docs"), "bbb\n")
        self.assertIn("푸시 성공", cli.wiki_record("projects/app", "x", "p"))
        self.assertEqual({"aaa", "bbb"}, set(self.remote_file(".imported-docs").split()))
        self.assert_clean()

    def test_원격에_연결할_수_없으면_실패라고_알림(self):
        self.git("remote", "set-url", "origin", os.path.join(self.tmp.name, "none.git"))
        self.assertIn("푸시 실패", cli.wiki_record("projects/app", "x", "p"))


class Originals(Base):
    def cli_run(self, args, data):
        env = {**os.environ, "MBTA_WIKI": self.wiki, "MBTA_WIKI_LOCK": cli.WIKI_LOCK_FILE}
        res = subprocess.run([sys.executable, SCRIPT, *args], input=data, capture_output=True, env=env, timeout=30)
        return res.stdout.decode("utf-8")

    def test_원문을_가려서_raw_에_남기고_경로를_돌려줌(self):
        out = self.cli_run(["raw-save", "web-2026-01-01.md"], f"# 질문\nq\n키 {FAKE}\n".encode())
        self.assertTrue(out.startswith("200\n"), out)
        path = out.split('"path": "')[1].split('"')[0]
        self.assertTrue(path.startswith("raw/imports/"))
        saved = read(os.path.join(self.root, path))
        self.assertIn("# 질문", saved)
        self.assertNotIn(FAKE, saved)

    def test_CP949_는_UTF_8_로_남고_같은_이름은_덮지_않음(self):
        a = cli.wiki_raw_save("memo.csv", CP949)[1]["path"]
        b = cli.wiki_raw_save("memo.csv", b"two")[1]["path"]
        self.assertNotEqual(a, b)
        self.assertTrue(a.endswith(".csv.txt"))
        self.assertEqual(CP949.decode("cp949"), read(os.path.join(self.root, a)))

    def test_token_이_든_이름은_남기고_비밀_파일_이름만_바꿈(self):
        kept = cli.wiki_raw_save("token-설계.md", b"needleword")[1]["path"]
        self.assertTrue(kept.endswith("token-설계.md"))
        self.assertIn(kept, cli.wiki_search("needleword"))
        renamed = cli.wiki_raw_save("token.md", b"x")[1]["path"]
        self.assertTrue(renamed.endswith("-doc.md"), renamed)

    def test_비밀값이_든_PDF_는_저장하지_않음(self):
        code, _ = cli.wiki_raw_save("a.pdf", b"%PDF-1.4\n" + FAKE.encode())
        self.assertEqual(400, code)

    def test_넣기_MCP_의_출처는_저장한_원문을_가리킴(self):
        msg = {"id": 1, "method": "tools/call", "params": {"name": "wiki_record", "arguments": {
            "page": "p", "fact": "f", "source": "문서.pdf"}}}
        cli.wiki_mcp_handle(msg, "raw/imports/x.md")
        self.assertIn("출처: raw/imports/x.md (문서.pdf) |", read(os.path.join(self.wiki, "p.md")))


class ImportedNames(Base):
    PEM = "-----BEGIN RSA PRIVATE KEY-----\n" + "FAKEFAKEFAKE\n" * 100 + "-----END RSA PRIVATE KEY-----\n"

    def test_imports_안에서만_비밀_파일_이름_기준을_씀(self):
        body = f"gadgetword {FAKE}\n" + self.PEM
        # 같은 글은 검색에서 하나로 합치므로 파일마다 글을 다르게 함
        for n, rel in enumerate(("imports/token-설계.md", "imports/MbtA-keyboard.md", "imports/token.md",
                                 "imports/passwords_20260101_000000.md", "daily/token-설계.md")):
            write(os.path.join(self.raw, rel), f"글 {n} {body}")
        hits = cli.wiki_raw_search("gadgetword", limit=10)
        self.assertEqual(["imports/MbtA-keyboard.md", "imports/token-설계.md"], sorted({h["rel_path"] for h in hits}))
        self.assertNotIn(FAKE, str(hits) + cli.wiki_search("gadgetword"))
        import sqlite3
        con = sqlite3.connect(os.environ["MBTA_WIKI_INDEX"])
        stored = str(con.execute("SELECT heading, text FROM raw_chunks").fetchall())
        con.close()
        self.assertNotIn(FAKE, stored)
        self.assertNotIn("FAKEFAKE", stored)


class ImportedMarker(Base):
    def test_점_파일은_페이지_목록과_검색에_안_나오고_오류도_없음(self):
        cli.wiki_record("good", "apple", "s")
        write(os.path.join(self.wiki, ".imported-docs"), b"\xff\xfe not utf8\n")
        self.assertEqual(["good"], [p["name"] for p in cli.wiki_get("/wiki/pages")[1]["pages"]])
        self.assertNotIn("imported", cli.wiki_search("apple"))
        self.assertEqual(200, cli.wiki_get("/wiki/graph")[0])


class RawSearch(Base):
    def setUp(self):
        super().setUp()
        cli.wiki_record("longapp", "apple 사실", "s")
        write(os.path.join(self.raw, "daily", "d.md"),
              f"## 배포 {FAKE} 기록\n" + "앞말 " * 100 + f"펫퍼민트 longapp 내용 zzzword\n토큰 {FAKE}\n")

    def test_제목의_비밀값을_가림(self):
        hit = cli.wiki_raw_search("zzzword")[0]
        self.assertNotIn(FAKE, str(hit))
        self.assertIn("zzzword", hit["snippet"])

    def test_예전_색인의_비밀값도_가림(self):
        cli.wiki_raw_search("zzzword")
        import sqlite3
        con = sqlite3.connect(os.environ["MBTA_WIKI_INDEX"])
        con.execute("UPDATE raw_chunks SET heading=?, text=text||?", (FAKE, " " + FAKE))
        con.commit()
        con.close()
        self.assertNotIn(FAKE, str(cli.wiki_raw_search("zzzword")))
        self.assertNotIn(FAKE, cli.wiki_search("zzzword"))

    def test_MCP_와_앱_검색이_원문을_구분해_보여줌(self):
        for query in ("펫퍼민트", "longapp은 zzzword"):
            text = self.call("wiki_search", query=query)
            self.assertIn("[원문] raw/daily/d.md", text)
            self.assertNotIn(FAKE, text)
            results = cli.wiki_get("/wiki/search?q=" + query.replace(" ", "+"))[1]["results"]
            self.assertIn(("raw/daily/d.md", "raw"), [(r["page"], r["kind"]) for r in results])

    def test_위키_결과의_형식은_그대로(self):
        self.assertRegex(self.call("wiki_search", query="apple"), r"^longapp \| \[f1\] apple 사실 \| 출처: s")
        self.assertEqual("일치하는 사실이 없습니다", self.call("wiki_search", query="qqqqqq"))


if __name__ == "__main__":
    unittest.main()
