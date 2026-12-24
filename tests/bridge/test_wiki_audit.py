"""2026-12-24 점검의 F1~F9 시험. 임시 폴더·임시 색인만 씀. 비밀값은 전부 가짜."""
import importlib.util
import os
import sqlite3
import subprocess
import sys
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
SCRIPT = os.path.join(HERE, "..", "..", "scripts", "mbta_wiki_cli.py")
spec = importlib.util.spec_from_file_location("mbta_wiki_cli_audit", SCRIPT)
cli = importlib.util.module_from_spec(spec)
spec.loader.exec_module(cli)

ENV = ("MBTA_WIKI_GIT", "MBTA_WIKI_INDEX", "MBTA_WIKI_RAW")
V = "Fake" + "Pw12345"
JWT = "eyJhbGciOiJGQUtFIn0" + ".eyJzdWIiOiJmYWtlIn0" + ".RmFrZVNpZ25hdHVyZQ"

# 가려야 하는 입력: (입력, 가린 뒤). 데스크톱 raw.rs 와 같은 기준
MASK = [
    (f'{{"password": "{V}"}}', '{"password": "[REDACTED]"}'),
    (f'{{"api_key": "{V}"}}', '{"api_key": "[REDACTED]"}'),
    (f'{{"access_token":"{V}"}}', '{"access_token":"[REDACTED]"}'),
    (f"{{'token': '{V}'}}", "{'token': '[REDACTED]'}"),
    (f'{{\\"password\\": \\"{V}\\"}}', '{\\"password\\": \\"[REDACTED]\\"}'),
    (f'{{"password": "a,b;{V}"}}', '{"password": "[REDACTED]"}'),
    (f"비밀번호: {V}", "비밀번호: [REDACTED]"),
    (f"비밀번호 = {V}를 씀", "비밀번호 = [REDACTED]를 씀"),
    (f'"비밀번호": "{V}"', '"비밀번호": "[REDACTED]"'),
    (f"암호: {V}, 끝", "암호: [REDACTED], 끝"),
    (f"키는 {JWT}입니다", "키는 [REDACTED]입니다"),
    (f"https://user:{V}@example.com/a", "https://user:[REDACTED]@example.com/a"),
    (f"redis://:{V}@localhost:6379", "redis://:[REDACTED]@localhost:6379"),
    (f"password={V}", "password=[REDACTED]"),
]
# 가리면 안 되는 입력
KEEP = [
    "비밀번호: 8자 이상으로 정함",
    "비밀번호: 사용하지 않음",
    "비밀번호: 영문과숫자를섞어서 만듦",
    "비밀번호를 바꾸는 화면을 고침",
    "비밀번호 관리: 브라우저에 맡김",
    "암호화: AES-256-GCM 을 씀",
    "암호 규칙은 concepts/password 에 있음",
    "토큰을 아끼려고 max_tokens: 100000 으로 정함",
    '{"max_tokens": 100000, "password": null}',
    '{"password": {"type": "string"}}',
    '{"password": "", "secret": false}',
    "eyJ 로 시작하면 JWT 임",
    "http://127.0.0.1:8000/wiki/page?name=a@b",
    "https://example.com:8080/@user",
    "git@github.com:owner/repo.git",
    "메일 a@example.com, 시각 12:30:45",
]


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
        self.db = os.path.join(self.tmp.name, "index.db")
        os.makedirs(self.wiki)
        self.saved = cli.WIKI_DIR, cli.WIKI_LOCK_FILE
        cli.WIKI_DIR, cli.WIKI_LOCK_FILE = self.wiki, os.path.join(self.tmp.name, "lock")
        self.env = {k: os.environ.get(k) for k in ENV}
        os.environ.update(MBTA_WIKI_GIT="0", MBTA_WIKI_INDEX=self.db, MBTA_WIKI_RAW=self.raw)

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

    def files(self):
        return sorted(os.path.relpath(os.path.join(d, f), self.wiki) for d, _, fs in os.walk(self.wiki) for f in fs)

    def index_and_log(self):
        write(os.path.join(self.wiki, "index.md"), "# Index\n")
        write(os.path.join(self.wiki, "log.md"), "# log\n")

    def assert_fts_ok(self):
        con = sqlite3.connect(self.db)
        try:
            for table in ("wiki_fts", "raw_fts"):
                con.execute(f"INSERT INTO {table}({table}, rank) VALUES('integrity-check', 1)")
        finally:
            con.close()


class F1Secrets(Base):
    def test_가려야_하는_입력(self):
        for text, want in MASK:
            with self.subTest(text=text):
                self.assertEqual(want, cli._wiki_raw.redact_secrets(text))
                self.assertEqual(want, cli._wiki_raw.redact_secrets(want))  # 다시 가려도 같음

    def test_가리면_안_되는_입력(self):
        for text in KEEP:
            with self.subTest(text=text):
                self.assertEqual(text, cli._wiki_raw.redact_secrets(text))

    def test_어느_파일과_검색_결과에도_남지_않음(self):
        self.index_and_log()
        for i, (text, _) in enumerate(MASK):
            cli.wiki_record(f"p{i}", f"설정 {text}", f"대화 {text}")
            self.assertEqual(200, cli.wiki_raw_save(f"d{i}.json", f"needleword {text}".encode())[0])
        out = cli.wiki_search("설정") + cli.wiki_search("needleword") + str(cli.wiki_raw_search("needleword"))
        self.assertIn("[REDACTED]", out)
        for secret in (V, JWT):
            self.assertNotIn(secret, out)
            for folder, _, names in os.walk(self.tmp.name):
                for name in names:
                    with open(os.path.join(folder, name), "rb") as fh:
                        self.assertNotIn(secret.encode(), fh.read(), name)


class F2MdName(Base):
    def test_md_를_붙인_이름은_같은_페이지(self):
        cli.wiki_record("projects/새앱.md", "하나", "s")
        cli.wiki_record("projects/새앱", "둘", "s")
        cli.wiki_record("루트.MD", "셋", "s")
        self.assertEqual(["projects/새앱.md", "루트.md"], self.files())
        for name in ("projects/새앱.md", "projects/새앱"):
            self.assertIn("하나", cli.wiki_read(name))
            self.assertIn("둘", cli.wiki_read(name))
        with self.assertRaises(ValueError):
            cli.wiki_record(".md", "x", "s")


class F3Particles(Base):
    def test_두_글자_조사(self):
        cli.wiki_record("p", "키보드 음량 조절", "s")
        for query in ("키보드에서", "음량으로", "키보드까지", "키보드를"):
            with self.subTest(query=query):
                self.assertIn("키보드 음량 조절", cli.wiki_search(query))
        write(os.path.join(self.raw, "a.md"), "펫퍼민트 화분\n")
        self.assertIn("[원문] raw/a.md", cli.wiki_search("펫퍼민트에서"))


class F4Ended(Base):
    def setUp(self):
        super().setUp()
        self.index_and_log()
        rel = {"predicate": "depends_on", "target": "q"}
        cli.wiki_record("q", "대상", "s")
        cli.wiki_record("p", "포트는 1111번", "s", relation=rel)
        cli.wiki_record("p", "포트는 2222번", "s", "f1")

    def test_옛_값이_현재로_나오지_않음(self):
        hits = cli.wiki_search_hits("1111번")
        self.assertTrue(hits)
        self.assertEqual([], [h for h in hits if not h[0]])
        self.assertIn("- [[p]] — 포트는 2222번\n", self.page("index"))
        self.assertIn("1111번", self.page("log"))  # 기록 이력은 그대로

    def test_index_는_맨_뒤(self):
        self.assertEqual("index", cli.wiki_search_hits("포트는")[-1][2])

    def test_사람이_고친_index_설명은_그대로(self):
        write(os.path.join(self.wiki, "index.md"), "# Index\n- [[p]] — 직접 쓴 설명\n")
        cli.wiki_record("p", "포트는 3333번", "s", "f2")
        self.assertEqual("# Index\n- [[p]] — 직접 쓴 설명\n", self.page("index"))

    def test_끝난_관계는_나오지_않음(self):
        self.assertEqual([], cli.wiki_edges())
        lines = cli.wiki_search("p 의존 관계").splitlines()
        self.assertEqual([], [line for line in lines if line.startswith("관계:")])


class F5Cp949(Base):
    def test_CP949_원문을_찾고_비밀값을_가림(self):
        path = cli.wiki_raw_save("메모.txt", f"펫퍼민트 화분\n비밀번호: {V}\n".encode("cp949"))[1]["path"]
        self.assertIn(path, cli.wiki_search("펫퍼민트"))
        self.assertEqual("펫퍼민트 화분\n비밀번호: [REDACTED]\n", read(os.path.join(self.root, path)))

    def test_손으로_넣은_CP949_파일도_찾음(self):
        write(os.path.join(self.raw, "a.txt"), "펫퍼민트 화분\n".encode("cp949"))
        self.assertIn("raw/a.txt", cli.wiki_search("펫퍼민트"))

    def test_CP949_도_아니면_바이트_그대로(self):
        for data in (b"caf\xe9 zebra\n", "한글 문서".encode() + b"\xff\n", b"\x80\x81\xff\x00"):
            path = cli.wiki_raw_save("a.txt", data)[1]["path"]
            with open(os.path.join(self.root, path), "rb") as fh:
                self.assertEqual(data, fh.read())


class F6RawAnyWord(Base):
    def setUp(self):
        super().setUp()
        write(os.path.join(self.raw, "z.md"), "펫퍼민트 화분을 샀다\n")
        for i in range(12):
            write(os.path.join(self.raw, f"a{i:02}.md"), f"내용 알려줘 {i}\n")

    def test_한_낱말만_맞아도_찾고_드문_낱말이_먼저(self):
        for query in ("펫퍼민트 언제 샀지", "펫퍼민트 내용 알려줘", "펫퍼민트에서 내용을 알려줘"):
            with self.subTest(query=query):
                self.assertEqual("z.md", cli.wiki_raw_search(query)[0]["rel_path"])
                self.assertIn("[원문] raw/z.md", cli.wiki_search(query))

    def test_페이지_이름이_붙은_질문(self):
        cli.wiki_record("longapp", "apple", "a00.md")
        self.assertIn("[원문] raw/z.md", cli.wiki_search("longapp은 펫퍼민트"))

    def test_모두_맞는_결과가_있으면_그것만(self):
        # 출처로 좁힌 범위의 일부 일치가, 범위 밖의 모두 일치를 가리면 안 됨
        cli.wiki_record("longapp", "apple", "a00.md")
        write(os.path.join(self.raw, "b.md"), "펫퍼민트 내용 정리\n")
        hits = cli.wiki_raw_search("펫퍼민트 내용", pages=["longapp"])
        self.assertEqual(["b.md"], [h["rel_path"] for h in hits])


class F7LongName(Base):
    def test_긴_이름은_거절하고_파일이_없음(self):
        for page in ("가" * 81, "projects/" + "가" * 81, "😀" * 70, "/".join(["가나다라마바사"] * 40)):
            with self.subTest(page=page[:12]):
                with self.assertRaisesRegex(ValueError, "너무 깁니다"):
                    cli.wiki_record(page, "x", "s")
        self.assertEqual([], self.files())

    def test_80자까지는_쓰고_뒤만_다른_이름은_나뉨(self):
        names = ["가" * 80, "projects/" + "나" * 40 + "하나", "projects/" + "나" * 40 + "둘"]
        for name in names:
            cli.wiki_record(name, f"사실 {len(name)}", "s")
            self.assertIn(f"사실 {len(name)}", cli.wiki_read(name))
        self.assertEqual(sorted(n + ".md" for n in names), self.files())


class F8Interrupted(Base):
    def test_다시_기록하면_index_에_한_번_들어가고_동기화함(self):
        cli.wiki_record("projects/p", "포트 1", "s")
        self.index_and_log()
        synced, original = [], cli.wiki_git_sync
        cli.wiki_git_sync = lambda name: synced.append(name) or ""
        try:
            for _ in range(2):
                self.assertIn("다시 쓰지 않음", cli.wiki_record("projects/p", "포트 1", "s"))
        finally:
            cli.wiki_git_sync = original
        self.assertEqual(1, self.page("index").count("[[projects/p]]"))
        self.assertEqual(["projects/p"] * 2, synced)
        self.assertEqual(1, self.page("projects/p").count("- [f"))


class F9Index(Base):
    def test_번호가_겹쳐도_색인이_온전함(self):
        path = os.path.join(self.wiki, "p.md")
        for extra in ("", "- [f2] 셋째 | 출처: s | 2026-01-01~\n"):
            write(path, "# p\n\n- [f1] 첫째 | 출처: s | 2026-01-01~\n- [f1] 둘째 | 출처: s | 2026-01-01~\n" + extra)
            idx = cli._WikiIndex(self.db)
            cli.wiki_edges()
            self.assertEqual(3 if extra else 2, idx.count())
            self.assert_fts_ok()

    def test_예전_색인은_비우고_새로_만듦(self):
        con = sqlite3.connect(self.db)
        con.executescript("""
            CREATE TABLE wiki_chunks(id INTEGER PRIMARY KEY, page TEXT NOT NULL, fact_id TEXT NOT NULL, text TEXT NOT NULL,
              src TEXT NOT NULL, start TEXT NOT NULL, "end" TEXT NOT NULL DEFAULT '', ended INTEGER NOT NULL DEFAULT 0, UNIQUE(page, fact_id));
            CREATE TABLE raw_sources(rel_path TEXT PRIMARY KEY, mtime_ns INTEGER NOT NULL, size INTEGER NOT NULL, sha256 TEXT NOT NULL DEFAULT '');
            CREATE TABLE raw_chunks(id INTEGER PRIMARY KEY, rel_path TEXT NOT NULL, chunk_idx INTEGER NOT NULL,
              heading TEXT NOT NULL DEFAULT '', text TEXT NOT NULL, UNIQUE(rel_path, chunk_idx));
            CREATE VIRTUAL TABLE raw_fts USING fts5(text, heading, rel_path, content='raw_chunks', content_rowid='id', tokenize='trigram');
        """)
        con.execute("INSERT INTO raw_chunks VALUES(1, 'a.md', 0, '', ?)", (f"zebra {V}",))
        con.execute("INSERT INTO raw_fts(rowid, text, heading, rel_path) VALUES(1, ?, '', 'a.md')", (f"zebra {V}",))
        con.commit()
        con.close()
        write(os.path.join(self.raw, "a.md"), f'zebra {{"password": "{V}"}}\n')
        self.assertEqual("a.md", cli.wiki_raw_search("zebra")[0]["rel_path"])
        self.assert_fts_ok()
        with open(self.db, "rb") as fh:
            data = fh.read()
        self.assertNotIn(V.encode(), data)
        self.assertNotIn(b"UNIQUE(page, fact_id)", data)

    def test_여러_프로세스가_함께_색인해도_온전함(self):
        for i in range(40):
            write(os.path.join(self.raw, f"n{i}.md"), f"낱말{i} " * 200)
            write(os.path.join(self.wiki, f"w{i}.md"), f"# w{i}\n\n- [f1] 사실{i} | 출처: s | 2026-01-01~\n")
        code = "import sys; sys.path.insert(0, sys.argv[1]); import mbta_wiki_cli as c; c.wiki_edges(); c.wiki_raw_search('낱말1')"
        env = {**os.environ, "MBTA_WIKI": self.wiki, "MBTA_WIKI_LOCK": cli.WIKI_LOCK_FILE}
        for _ in range(3):
            if os.path.exists(self.db):
                os.unlink(self.db)
            procs = [subprocess.Popen([sys.executable, "-c", code, os.path.dirname(SCRIPT)], env=env, stderr=subprocess.PIPE)
                     for _ in range(3)]
            for p in procs:
                self.assertEqual(b"", p.communicate(timeout=60)[1])
            self.assert_fts_ok()
            con = sqlite3.connect(self.db)
            self.assertEqual((40,), con.execute("SELECT COUNT(*) FROM wiki_chunks").fetchone())
            con.close()


if __name__ == "__main__":
    unittest.main()
