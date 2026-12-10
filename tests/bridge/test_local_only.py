"""브리지가 웹페이지(브라우저)·DNS 리바인딩 요청을 거부하는지 시험

실행: python3 -m unittest tests/bridge/test_local_only.py
"""
import http.server
import importlib.util
import os
import threading
import unittest
import urllib.error
import urllib.request

ROOT = os.path.join(os.path.dirname(__file__), "..", "..")
spec = importlib.util.spec_from_file_location("mbta_bridge_local", os.path.join(ROOT, "scripts", "mbta-bridge.py"))
bridge = importlib.util.module_from_spec(spec)
spec.loader.exec_module(bridge)


class LocalOnlyTest(unittest.TestCase):
    def setUp(self):
        self.server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), bridge.BridgeHandler)
        self.port = self.server.server_address[1]
        threading.Thread(target=self.server.serve_forever, daemon=True).start()

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()

    def status(self, headers):
        req = urllib.request.Request(f"http://127.0.0.1:{self.port}/health", headers=headers)
        try:
            with urllib.request.urlopen(req, timeout=5) as r:
                return r.status
        except urllib.error.HTTPError as e:
            return e.code

    def test_로컬_도구_요청은_받는다(self):
        self.assertEqual(self.status({}), 200)
        self.assertEqual(self.status({"Host": f"localhost:{self.port}"}), 200)

    def test_웹페이지가_보낸_요청은_거부한다(self):
        self.assertEqual(self.status({"Origin": "https://evil.example"}), 401)

    def test_다른_호스트_이름으로_온_요청은_거부한다(self):
        self.assertEqual(self.status({"Host": f"evil.example:{self.port}"}), 401)


if __name__ == "__main__":
    unittest.main()
