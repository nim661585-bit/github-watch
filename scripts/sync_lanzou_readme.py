#!/usr/bin/env python3
"""把最新蓝奏云分享链接同步到 README 的 LANZOU_START/END 标记区块。

用法：LANZOU_URL=... LANZOU_PWD=... VERSION=... python3 scripts/sync_lanzou_readme.py
仅在链接确实变化时改写 README 并打印 changed=true，供工作流决定是否提交。
"""
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
README = os.path.join(ROOT, "README.md")
START = "<!-- LANZOU_START -->"
END = "<!-- LANZOU_END -->"

url = os.environ.get("LANZOU_URL", "").strip() or os.environ.get("LANZOU_FILE_URL", "").strip()
pwd = os.environ.get("LANZOU_PWD", "").strip()
version = os.environ.get("VERSION", "").strip()

if not url:
    print("未提供 LANZOU_URL，跳过 README 同步")
    sys.exit(0)

text = open(README, encoding="utf-8").read()
line = f"**蓝奏云备用下载（国内加速·全部版本）**：{url}"
if pwd:
    line += f" 提取码：`{pwd}`"
line += "（文件夹内集中存放各版本安装包，新版本由 Actions 自动上传并同步到此处）"
block = f"{START}\n{line}\n{END}"

pattern = re.compile(re.escape(START) + r"[\s\S]*?" + re.escape(END))
if not pattern.search(text):
    print("README 中未找到 LANZOU 标记区块，跳过", file=sys.stderr)
    sys.exit(0)

new_text = pattern.sub(lambda _: block, text, count=1)
if new_text == text:
    print("README 蓝奏云链接已是最新，无需改动")
else:
    open(README, "w", encoding="utf-8").write(new_text)
    print("已更新 README 蓝奏云链接")
