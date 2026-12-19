"""테스트에서 scripts/mbta_wiki_cli.py 를 안전하게 불러오는 공통 로더.

Phase 1 에서 scripts/mbta_wiki/ 패키지가 분리되어도 import 경로가 깨지지 않도록
scripts/ 디렉터리를 sys.path 에 한 번만 등록한다.
"""
import importlib.util
import os
import sys

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
SCRIPTS_DIR = os.path.join(ROOT, "scripts")
BRIDGE_PY = os.path.join(SCRIPTS_DIR, "mbta_wiki_cli.py")

_CACHE = {}


def load_bridge(module_name="mbta_bridge_shared"):
    """mbta_wiki_cli.py 모듈을 로드해 반환한다 (같은 이름은 캐시 재사용)."""
    if SCRIPTS_DIR not in sys.path:
        sys.path.insert(0, SCRIPTS_DIR)
    if module_name not in _CACHE:
        spec = importlib.util.spec_from_file_location(module_name, BRIDGE_PY)
        mod = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(mod)
        _CACHE[module_name] = mod
    return _CACHE[module_name]
