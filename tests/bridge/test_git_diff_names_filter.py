"""/git/diff-names 시스템·빌드 미추적 경로 오탐 필터링 테스트."""
import http.client
import http.server
import importlib.util
import json
import os
import subprocess
import tempfile
import threading
import unittest

ROOT = os.path.join(os.path.dirname(__file__), "..", "..")
spec = importlib.util.spec_from_file_location("mbta_bridge_diff_filter", os.path.join(ROOT, "scripts", "mbta-bridge.py"))
bridge = importlib.util.module_from_spec(spec)
spec.loader.exec_module(bridge)


class DiffNamesIgnoreHelperTest(unittest.TestCase):
    def test_ignores_local_system_and_build_paths(self):
        ignored = [
            ".mbta",
            ".mbta/plans/07afafcd_s17.md",
            "./.mbta/state.json",
            "mbta-wiki-egui/target/.rustc_info.json",
            "mbta-wiki-egui/target/debug/.cargo-lock",
            "mbta-wiki-egui/Cargo.lock",
            "mbta-wiki-rs/target/debug/app",
            "target/release/bin",
            "tests/bridge/__pycache__/mod.pyc",
            ".pytest_cache/v/cache/lastfailed",
            "sub/.DS_Store",
        ]
        for path in ignored:
            self.assertTrue(bridge._is_ignored_diff_path(path), f"무시되어야 할 경로: {path}")

    def test_keeps_real_source_and_tracked_lock_files(self):
        kept = [
            "scripts/mbta-bridge.py",
            "app/src/main/java/com/mbta/app/orch/v2/MechanicalGate.kt",
            "tests/bridge/test_bridge_perf_124.py",
            "mbta-wiki-rs/Cargo.lock",
            "app/build.gradle.kts",
        ]
        for path in kept:
            self.assertFalse(bridge._is_ignored_diff_path(path), f"유지되어야 할 경로: {path}")


class GitDiffNamesEndpointFilterTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(ignore_cleanup_errors=True)
        self.repo = os.path.join(self.tmp.name, "repo")
        os.makedirs(self.repo, exist_ok=True)
        subprocess.run(["git", "-C", self.repo, "init"], check=True, capture_output=True)
        subprocess.run(["git", "-C", self.repo, "config", "user.email", "test@example.com"], check=True, capture_output=True)
        subprocess.run(["git", "-C", self.repo, "config", "user.name", "Test"], check=True, capture_output=True)
        with open(os.path.join(self.repo, "main.py"), "w", encoding="utf-8") as f:
            f.write("print('v1')\n")
        subprocess.run(["git", "-C", self.repo, "add", "main.py"], check=True, capture_output=True)
        subprocess.run(["git", "-C", self.repo, "commit", "-m", "init"], check=True, capture_output=True)

        self.server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), bridge.BridgeHandler)
        self.server.daemon_threads = True
        self.port = self.server.server_address[1]
        threading.Thread(target=self.server.serve_forever, daemon=True).start()

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        self.tmp.cleanup()

    def _post_diff_names(self, cwd, base="HEAD"):
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=5)
        try:
            body = json.dumps({"cwd": cwd, "base": base}).encode("utf-8")
            conn.request("POST", "/git/diff-names", body=body, headers={"Content-Type": "application/json", "Connection": "close"})
            resp = conn.getresponse()
            return resp.status, json.loads(resp.read().decode("utf-8"))
        finally:
            conn.close()

    def test_filters_system_untracked_paths_but_keeps_real_changes(self):
        # 실제 수정 + 실제 신규 파일
        with open(os.path.join(self.repo, "main.py"), "w", encoding="utf-8") as f:
            f.write("print('v2')\n")
        with open(os.path.join(self.repo, "new_feature.py"), "w", encoding="utf-8") as f:
            f.write("x = 1\n")

        # 오탐 유발 로컬 시스템·빌드 미추적 파일들
        for rel in (
            ".mbta/plans/07afafcd_s17.md",
            "mbta-wiki-egui/target/debug/.cargo-lock",
            "mbta-wiki-egui/Cargo.lock",
            "tests/__pycache__/foo.pyc",
        ):
            full = os.path.join(self.repo, rel)
            os.makedirs(os.path.dirname(full), exist_ok=True)
            with open(full, "w", encoding="utf-8") as f:
                f.write("ignored\n")

        status, res = self._post_diff_names(self.repo)
        self.assertEqual(status, 200)
        self.assertTrue(res.get("ok"))
        self.assertEqual(sorted(res.get("files", [])), ["main.py", "new_feature.py"])


if __name__ == "__main__":
    unittest.main()
