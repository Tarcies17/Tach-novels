"""
Generates the Tachimanga / Mihon / Tachiyomi extension repository directory (`repo/`):
  - repo/apk/*.apk
  - repo/icon/<pkg>.png
  - repo/index.json
  - repo/index.min.json
  - repo/repo.json
  - repo/index.html
"""
import hashlib
import json
import os
import shutil
import sys

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
REPO_DIR = os.path.join(ROOT, "repo")
APK_DIR = os.path.join(REPO_DIR, "apk")
ICON_DIR = os.path.join(REPO_DIR, "icon")

LIB_VERSION = "1.4"

EXTENSIONS = [
    {
        "module_dir": "src/zh/bilinovel",
        "pkg_suffix": "bilinovel",
        "lang": "zh",
        "ext_name": "哔哩轻小说 (轻小说)",
        "source_name": "哔哩轻小说",
        "base_url": "https://www.bilinovel.com",
        "version_code": 3,
        "nsfw": 0,
    },
    {
        "module_dir": "src/zh/lightnovel",
        "pkg_suffix": "lightnovel",
        "lang": "zh",
        "ext_name": "轻之国度 (简体日轻)",
        "source_name": "轻之国度",
        "base_url": "https://www.lightnovel.fun",
        "version_code": 1,
        "nsfw": 0,
    },
    {
        "module_dir": "src/zh/lnovel",
        "pkg_suffix": "lnovel",
        "lang": "zh",
        "ext_name": "轻小说百科 (简体日轻)",
        "source_name": "轻小说百科",
        "base_url": "https://lnovel.org",
        "version_code": 1,
        "nsfw": 0,
    },
    {
        "module_dir": "src/zh/wenku8",
        "pkg_suffix": "wenku8",
        "lang": "zh",
        "ext_name": "轻小说文库 (轻小说)",
        "source_name": "轻小说文库",
        "base_url": "https://www.wenku8.net",
        "version_code": 3,
        "nsfw": 0,
    },
    {
        "module_dir": "src/zh/esjzone",
        "pkg_suffix": "esjzone",
        "lang": "zh",
        "ext_name": "ESJ Zone (轻小说)",
        "source_name": "ESJ Zone",
        "base_url": "https://www.esjzone.cc",
        "version_code": 2,
        "nsfw": 0,
    },
    {
        "module_dir": "src/zh/hikarinagi",
        "pkg_suffix": "hikarinagi",
        "lang": "zh",
        "ext_name": "Hikarinagi 光凪轻小说",
        "source_name": "Hikarinagi 光凪轻小说",
        "base_url": "https://www.hikarinagi.org",
        "version_code": 6,
        "nsfw": 0,
    },
    {
        "module_dir": "src/zh/biliwenku",
        "pkg_suffix": "biliwenku",
        "lang": "zh",
        "ext_name": "哔哩轻小说文库 (简体日轻)",
        "source_name": "哔哩轻小说文库",
        "base_url": "https://www.biliwenku.com",
        "version_code": 1,
        "nsfw": 0,
    },
    {
        "module_dir": "src/zh/wowenku",
        "pkg_suffix": "wowenku",
        "lang": "zh",
        "ext_name": "神凑轻小说文库 (简体日轻)",
        "source_name": "神凑轻小说文库",
        "base_url": "https://www.wowenku.com",
        "version_code": 2,
        "nsfw": 0,
    },
    {
        "module_dir": "src/zh/sfacg",
        "pkg_suffix": "sfacg",
        "lang": "zh",
        "ext_name": "SF轻小说 · 菠萝包 (轻小说)",
        "source_name": "SF轻小说",
        "base_url": "https://book.sfacg.com",
        "version_code": 2,
        "nsfw": 0,
    },
    {
        "module_dir": "src/zh/piaotia",
        "pkg_suffix": "piaotia",
        "lang": "zh",
        "ext_name": "飘天文学 (简体小说)",
        "source_name": "飘天文学",
        "base_url": "https://www.piaotia.com",
        "version_code": 2,
        "nsfw": 0,
    },
    {
        "module_dir": "src/zh/quanben",
        "pkg_suffix": "quanben",
        "lang": "zh",
        "ext_name": "全本小说网 (简体小说)",
        "source_name": "全本小说网",
        "base_url": "https://www.quanben.io",
        "version_code": 3,
        "nsfw": 0,
    },
    {
        "module_dir": "src/zh/faloo",
        "pkg_suffix": "faloo",
        "lang": "zh",
        "ext_name": "飞卢小说网 (同人轻小说)",
        "source_name": "飞卢小说网",
        "base_url": "https://b.faloo.com",
        "version_code": 2,
        "nsfw": 0,
    },
    {
        "module_dir": "src/ja/syosetu",
        "pkg_suffix": "syosetu",
        "lang": "ja",
        "ext_name": "小説家になろう (轻小说)",
        "source_name": "小説家になろう",
        "base_url": "https://ncode.syosetu.com",
        "version_code": 3,
        "nsfw": 0,
    },
    {
        "module_dir": "src/ja/kakuyomu",
        "pkg_suffix": "kakuyomu",
        "lang": "ja",
        "ext_name": "カクヨム (Kakuyomu 轻小说)",
        "source_name": "カクヨム",
        "base_url": "https://kakuyomu.jp",
        "version_code": 3,
        "nsfw": 0,
    },
    {
        "module_dir": "src/ja/alphapolis",
        "pkg_suffix": "alphapolis",
        "lang": "ja",
        "ext_name": "アルファポリス (AlphaPolis 轻小说)",
        "source_name": "アルファポリス",
        "base_url": "https://www.alphapolis.co.jp",
        "version_code": 2,
        "nsfw": 0,
    },
    {
        "module_dir": "src/ja/noveldays",
        "pkg_suffix": "noveldays",
        "lang": "ja",
        "ext_name": "NOVEL DAYS (讲谈社轻小说)",
        "source_name": "NOVEL DAYS",
        "base_url": "https://novel.daysneo.com",
        "version_code": 1,
        "nsfw": 0,
    },
]


def tachiyomi_source_id(name: str, lang: str, version_id: int = 1) -> str:
    """Exact match to eu.kanade.tachiyomi.source.online.HttpSource.id."""
    key = f"{name.lower()}/{lang}/{version_id}".encode("utf-8")
    digest = hashlib.md5(key).digest()
    val = 0
    for i in range(8):
        val |= (digest[i] & 0xFF) << (8 * (7 - i))
    val &= 0x7FFFFFFFFFFFFFFF
    return str(val)


def find_built_apk(module_dir: str, version: str) -> str:
    release_dir = os.path.join(ROOT, module_dir, "build", "outputs", "apk", "release")
    if not os.path.isdir(release_dir):
        raise FileNotFoundError(f"Release APK directory missing: {release_dir}")
    apks = [f for f in os.listdir(release_dir) if f.endswith(".apk") and "unsigned" not in f]
    if not apks:
        raise FileNotFoundError(f"No signed release APK found in {release_dir} (check keystore/release.jks)")
    matched = [f for f in apks if f"-v{version}" in f]
    if matched:
        matched.sort()
        return os.path.join(release_dir, matched[0])
    apks.sort()
    return os.path.join(release_dir, apks[-1])


def main():
    existing_apks = {}
    if os.path.isdir(APK_DIR):
        for fname in os.listdir(APK_DIR):
            if fname.endswith(".apk"):
                with open(os.path.join(APK_DIR, fname), "rb") as f:
                    existing_apks[fname] = f.read()

    if os.path.exists(REPO_DIR):
        shutil.rmtree(REPO_DIR)
    os.makedirs(APK_DIR, exist_ok=True)
    os.makedirs(ICON_DIR, exist_ok=True)

    index = []
    for ext in EXTENSIONS:
        lang = ext["lang"]
        suffix = ext["pkg_suffix"]
        vcode = ext["version_code"]
        version = f"{LIB_VERSION}.{vcode}"
        pkg = f"eu.kanade.tachiyomi.extension.{lang}.{suffix}"
        apk_filename = f"tachiyomi-{lang}.{suffix}-v{version}.apk"

        dst_apk = os.path.join(APK_DIR, apk_filename)
        try:
            src_apk = find_built_apk(ext["module_dir"], version)
            shutil.copy2(src_apk, dst_apk)
        except FileNotFoundError:
            if apk_filename in existing_apks:
                with open(dst_apk, "wb") as f:
                    f.write(existing_apks[apk_filename])
            else:
                raise

        src_icon = os.path.join(ROOT, ext["module_dir"], "res", "mipmap-xxxhdpi", "ic_launcher.png")
        dst_icon = os.path.join(ICON_DIR, f"{pkg}.png")
        if os.path.exists(src_icon):
            shutil.copy2(src_icon, dst_icon)

        source_id = tachiyomi_source_id(ext["source_name"], lang, 1)
        entry = {
            "name": f"Tachiyomi: {ext['ext_name']}",
            "pkg": pkg,
            "apk": apk_filename,
            "lang": lang,
            "code": vcode,
            "version": version,
            "nsfw": ext["nsfw"],
            "sources": [
                {
                    "name": ext["source_name"],
                    "lang": lang,
                    "id": source_id,
                    "baseUrl": ext["base_url"],
                }
            ],
        }
        index.append(entry)
        print(f"Packaged {apk_filename} ({os.path.getsize(dst_apk):,} bytes) | sourceId={source_id}")

    with open(os.path.join(REPO_DIR, "index.json"), "w", encoding="utf-8") as f:
        json.dump(index, f, ensure_ascii=False, indent=2)

    with open(os.path.join(REPO_DIR, "index.min.json"), "w", encoding="utf-8") as f:
        json.dump(index, f, ensure_ascii=False, separators=(",", ":"))

    repo_meta = {
        "meta": {
            "name": "Tachimanga Light Novel Extensions",
            "shortName": "TachNovels",
            "website": "https://github.com/Tarcies17/Tach-novels",
            "signingKeyFingerprint": "1346f7f7abd54810ed780eff7a5d07e2fe279c5b8ed7335bdaedc89c47519f3f",
        }
    }
    with open(os.path.join(REPO_DIR, "repo.json"), "w", encoding="utf-8") as f:
        json.dump(repo_meta, f, ensure_ascii=False, indent=2)

    # Clean landing page for GitHub Pages or browser inspection
    rows = "\n".join(
        f'<tr><td><img src="icon/{e["pkg"]}.png" width="36" height="36" style="border-radius:8px;vertical-align:middle"/></td>'
        f'<td><strong>{e["sources"][0]["name"]}</strong><br/><small>{e["pkg"]}</small></td>'
        f'<td>{e["lang"]}</td><td>v{e["version"]}</td>'
        f'<td><a href="apk/{e["apk"]}">下载 APK</a></td></tr>'
        for e in index
    )
    html = f"""<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="utf-8"/>
<meta name="viewport" content="width=device-width,initial-scale=1"/>
<title>Tachimanga 轻小说扩展源仓库</title>
<style>
body{{font-family:-apple-system,BlinkMacSystemFont,"Segoe UI",sans-serif;max-width:860px;margin:40px auto;padding:0 20px;color:#1f2937;background:#faf8f4}}
h1{{margin-bottom:8px}} code{{background:#eee8dc;padding:4px 8px;border-radius:6px;word-break:break-all}}
table{{width:100%;border-collapse:collapse;background:#fff;border-radius:12px;overflow:hidden;box-shadow:0 2px 10px rgba(0,0,0,.06);margin-top:20px}}
th,td{{padding:12px 14px;border-bottom:1px solid #f0ece4;text-align:left}} th{{background:#f5efe0}}
a{{color:#2563eb;text-decoration:none}}
</style>
</head>
<body>
<h1>Tachimanga 轻小说扩展源仓库</h1>
<p>在 Tachimanga（iOS）中打开 <strong>浏览 → 插件 → 插件仓库 → +</strong>，粘贴下方任意一个仓库链接即可一键安装：</p>
<p>GitHub Raw：<br/><code>https://raw.githubusercontent.com/Tarcies17/Tach-novels/repo/index.min.json</code></p>
<p>jsDelivr 加速镜像：<br/><code>https://cdn.jsdelivr.net/gh/Tarcies17/Tach-novels@repo/index.min.json</code></p>
<table>
<thead><tr><th>图标</th><th>轻小说源</th><th>语言</th><th>版本</th><th>安装包</th></tr></thead>
<tbody>
{rows}
</tbody>
</table>
</body>
</html>
"""
    with open(os.path.join(REPO_DIR, "index.html"), "w", encoding="utf-8") as f:
        f.write(html)

    print(f"\nGenerated repo successfully in {REPO_DIR} ({len(index)} extensions)")


if __name__ == "__main__":
    main()
