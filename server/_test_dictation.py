# -*- coding: utf-8 -*-
"""听写逻辑冒烟测试。

覆盖 reveal、repeat、stop、新会话，以及真机 4e600656 的回放：
闲聊夹杂、答错、继续、repeat、结束、结束后再说结束。
"""
import os
import sys

os.chdir(os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.getcwd())
os.environ["DICTATION_TEST_AS_SCRIPT"] = "1"

from tests.core.test_dictation_flow import run_all

if __name__ == "__main__":
    run_all()
    print("\n✅ 听写逻辑冒烟测试全部通过")
