"""앱이 직접 실행하는 scripts/mbta_wiki_cli.py"""
import json
import os
import subprocess
import sys
import tempfile
import unittest

SCRIPT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "scripts", "mbta_wiki_cli.py")


class WikiCliTest(unittest.TestCase):
    def run_cli(self, wiki, args, stdin=""):
        env = dict(os.environ, MBTA_WIKI=wiki, MBTA_WIKI_GIT="0", MBTA_WIKI_LOCK=os.path.join(wiki, ".lock"),
                   MBTA_WIKI_INDEX=os.path.join(wiki, ".index.db"))
        out = subprocess.run([sys.executable, SCRIPT] + args, input=stdin, env=env, capture_output=True, text=True, timeout=30)
        self.assertEqual(0, out.returncode, out.stderr)
        return out.stdout

    def get(self, wiki, args, stdin=""):
        code, body = self.run_cli(wiki, args, stdin).split("\n", 1)
        return int(code), json.loads(body)

    def test_record_then_read(self):
        with tempfile.TemporaryDirectory() as wiki:
            code, body = self.get(wiki, ["record"], json.dumps({"page": "projects/test", "fact": "시험 사실", "source": "시험"}))
            self.assertEqual((200, True), (code, body["ok"]))
            self.assertEqual("projects/test", self.get(wiki, ["get", "/wiki/pages"])[1]["pages"][0]["name"])
            self.assertTrue(self.get(wiki, ["get", "/wiki/search?q=%EC%8B%9C%ED%97%98"])[1]["results"])
            self.assertEqual(200, self.get(wiki, ["get", "/wiki/page?name=projects/test"])[0])
            self.assertEqual(404, self.get(wiki, ["get", "/wiki/page?name=none"])[0])
            self.assertEqual(200, self.get(wiki, ["get", "/wiki/graph"])[0])

    def test_mcp_lists_tools(self):
        with tempfile.TemporaryDirectory() as wiki:
            out = self.run_cli(wiki, ["--wiki-mcp"], '{"jsonrpc":"2.0","id":1,"method":"tools/list"}\n')
            self.assertEqual(["wiki_search", "wiki_read", "wiki_record"], [t["name"] for t in json.loads(out)["result"]["tools"]])


if __name__ == "__main__":
    unittest.main()
