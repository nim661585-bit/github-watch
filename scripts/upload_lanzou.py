#!/usr/bin/env python3
"""把构建好的 APK 上传到蓝奏云，并把分享链接/提取码输出给 GitHub Actions。

蓝奏云没有官方开放 API，这里使用第三方库 lanzou-api 的 cookie 登录方式。
凭据只从环境变量读取，绝不写入仓库文件、日志或 Release 说明。

环境变量：
  LZ_COOKIE      必填，蓝奏云网页登录后的完整 Cookie 字符串（需含 ylogin、phpdisk_info）
  LZ_FOLDER_ID   可选，目标文件夹 ID，默认 -1（根目录）
  APK            必填，要上传的 APK 路径
  GITHUB_OUTPUT  可选，Actions 输出文件

输出到 GITHUB_OUTPUT / 标准输出：
  lanzou_url=<本版本单文件分享链接（自动更新备用源）>
  lanzou_pwd=<单文件提取码，可能为空>
  lanzou_folder_url=<文件夹分享链接（全部版本安装包）>
  lanzou_folder_pwd=<文件夹提取码>
"""
import os
import sys

try:
    from lanzou.api import LanZouCloud
except ImportError:
    print("缺少依赖 lanzou-api，请先执行 pip install lanzou-api==2.6.11", file=sys.stderr)
    sys.exit(2)


def parse_cookie(raw: str) -> dict:
    """把浏览器复制的 Cookie 字符串解析为 dict。"""
    out = {}
    for part in (raw or "").split(";"):
        part = part.strip()
        if not part or "=" not in part:
            continue
        k, v = part.split("=", 1)
        k, v = k.strip(), v.strip()
        if k:
            out[k] = v
    return out


def main() -> int:
    cookie = parse_cookie(os.environ.get("LZ_COOKIE", ""))
    missing = [k for k in ("ylogin", "phpdisk_info") if not cookie.get(k)]
    if missing:
        print("LZ_COOKIE 缺少必要字段：" + ", ".join(missing), file=sys.stderr)
        print("请在蓝奏云网页登录 https://pc.woozooo.com/ 后复制完整 Cookie 存入仓库 Secret LZ_COOKIE。", file=sys.stderr)
        return 2

    apk = os.environ.get("APK", "").strip()
    if not apk or not os.path.isfile(apk):
        print("未找到 APK 文件：" + apk, file=sys.stderr)
        return 2

    try:
        folder_id = int(os.environ.get("LZ_FOLDER_ID", "-1").strip() or "-1")
    except ValueError:
        folder_id = -1

    lz = LanZouCloud()
    code = lz.login_by_cookie(cookie)
    if code != LanZouCloud.SUCCESS:
        print(f"蓝奏云 Cookie 登录失败（code={code}），Cookie 可能已过期，请重新复制更新 LZ_COOKIE。", file=sys.stderr)
        return 1

    code = lz.upload_file(apk, folder_id=folder_id)
    if code != LanZouCloud.SUCCESS:
        print(f"蓝奏云上传失败（code={code}，文件 {os.path.basename(apk)}）", file=sys.stderr)
        return 1

    # upload_file 返回状态码而非文件 ID；上传成功（同名文件会被自动覆盖）后按文件名查 ID
    filename = os.path.basename(apk)
    file_list = lz.get_file_list(folder_id)
    found = file_list.find_by_name(filename) if hasattr(file_list, "find_by_name") else None
    if found is None:
        print(f"上传后未在蓝奏云找到文件：{filename}", file=sys.stderr)
        return 1
    fid = found.id

    share = lz.get_share_info(fid, is_file=True)
    if share.code != LanZouCloud.SUCCESS or not share.url:
        print(f"获取蓝奏云分享链接失败（code={share.code}）", file=sys.stderr)
        return 1

    url = share.url.strip()
    pwd = (share.pwd or "").strip()

    # 上传到文件夹时，同时取文件夹分享链接（全部版本安装包集中在这里）
    folder_url, folder_pwd = url, pwd
    if folder_id > 0:
        fshare = lz.get_share_info(folder_id, is_file=False)
        if fshare.code == LanZouCloud.SUCCESS and fshare.url:
            folder_url = fshare.url.strip()
            folder_pwd = (fshare.pwd or "").strip()
        else:
            print(f"获取蓝奏云文件夹分享链接失败（code={fshare.code}），回退为本文件链接", file=sys.stderr)

    print(f"蓝奏云上传成功：{os.path.basename(apk)} -> {url}" + (f" 提取码：{pwd}" if pwd else ""))
    print(f"蓝奏云文件夹（全部版本）：{folder_url}" + (f" 提取码：{folder_pwd}" if folder_pwd else ""))

    out_path = os.environ.get("GITHUB_OUTPUT", "")
    lines = [
        f"lanzou_url={url}", f"lanzou_pwd={pwd}",
        f"lanzou_folder_url={folder_url}", f"lanzou_folder_pwd={folder_pwd}",
    ]
    if out_path:
        with open(out_path, "a", encoding="utf-8") as f:
            for line in lines:
                f.write(line + "\n")
    else:
        for line in lines:
            print(line)
    return 0


if __name__ == "__main__":
    sys.exit(main())
