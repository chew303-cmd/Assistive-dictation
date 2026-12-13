import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

from diagnosis import self_check


def test_python_rules_match_backend_cases():
    self_check()
