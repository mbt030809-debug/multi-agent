import importlib.util
import os
import tempfile
import unittest

BRIDGE_PATH = os.path.abspath(os.path.join(os.path.dirname(__file__), "../../scripts/mbta-bridge.py"))
_spec = importlib.util.spec_from_file_location("mbta_bridge_spill_test", BRIDGE_PATH)
bridge = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(bridge)


class AgySpillTests(unittest.TestCase):
    def test_oversized_prompt_is_spilled_to_txt_file(self):
        big = "가" * 25000  # 75,000 bytes > 60,000
        self.assertTrue(bridge.prompt_too_big_for_argv(big))
        with tempfile.TemporaryDirectory() as tmp:
            short_prompt, fpath = bridge.build_spilled_prompt(big, prefix="agy_prompt", upload_dir=tmp)
            self.assertFalse(bridge.prompt_too_big_for_argv(short_prompt))
            self.assertTrue(os.path.exists(fpath))
            self.assertTrue(fpath.endswith(".txt"))
            self.assertIn(fpath, short_prompt)
            with open(fpath, encoding="utf-8") as f:
                self.assertEqual(f.read(), big)


if __name__ == "__main__":
    unittest.main()
