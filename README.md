# Tachimanga 轻小说源扩展仓库 (Light Novel Extensions)

专为苹果 **Tachimanga（iOS / iPadOS）** 以及 **Mihon / Tachiyomi / Suwayomi** 开发的纯客户端轻小说扩展源集合。

> **核心原理**：Tachimanga 原生仅支持图片阅读。本插件内置 100% 纯 Kotlin 编写的 **TrueType 字体光栅化与中文排版渲染引擎**（零 `android.graphics` / `java.awt` 依赖，彻底避免 Tachimanga / Suwayomi 的 `Stub!` 崩溃报错），在本地将小说章节动态排版为高清抗锯齿 PNG 页面，并原样保留原版高清插图与阅读顺序，支持离线缓存下载。

---

## 包含的 14 个轻小说与网文源

| 图标 | 插件名 | 语言 | 站点 / 特性 |
| :---: | :--- | :---: | :--- |
| <img src="src/zh/bilinovel/res/mipmap-xxxhdpi/ic_launcher.png" width="32"/> | **哔哩轻小说** | `zh` | 默认 `tw.linovelib.com`（无 CF 盾、正文完整），支持多页章节自动拼接、隐藏章节跳转与全套文库筛选 |
| <img src="src/zh/biliwenku/res/mipmap-xxxhdpi/ic_launcher.png" width="32"/> | **哔哩轻小说文库** | `zh` | 纯简体中文日本轻小说文库（`biliwenku.com`），收录电击/富士见/角川/MFJ/小学馆等 14 大文库与原版插图，免登录、无 CF 挑战、支持全文搜索与全本完结榜 |
| <img src="src/zh/wowenku/res/mipmap-xxxhdpi/ic_launcher.png" width="32"/> | **神凑轻小说文库** | `zh` | 纯简体中文老牌日轻文库（`wowenku.com`），278 页经典与热门日轻书库，带 `pic.777743.xyz` 原版插图、分卷目录、新番/完结/多维度榜单 |
| <img src="src/zh/wenku8/res/mipmap-xxxhdpi/ic_launcher.png" width="32"/> | **轻小说文库** | `zh` | 支持 `wenku8.net`、简繁切换（GBK/Big5）、`pic.777743.xyz` 插图加速；已同步 WebView UA 修复 CF 验证循环（注：部分网络 IP 可能被 CF 403 直接封禁） |
| <img src="src/zh/esjzone/res/mipmap-xxxhdpi/ic_launcher.png" width="32"/> | **ESJ Zone** | `zh` | 支持 `esjzone.cc` / `esjzone.one`（已移除失效的 `esjzone.me`）、自动识别正序/倒序章节、`<details>` 分卷解析、分类与标签搜索 |
| <img src="src/zh/hikarinagi/res/mipmap-xxxhdpi/ic_launcher.png" width="32"/> | **Hikarinagi 光凪轻小说** | `zh` | 对接 `hikarinagi.org` v3 接口浏览/排行/搜索，支持通过 Tachimanga WebView 登录个人账号读取完整 EPUB 分卷并本地持久化缓存（不重复消耗额度） |
| <img src="src/zh/sfacg/res/mipmap-xxxhdpi/ic_launcher.png" width="32"/> | **SF轻小说 · 菠萝包** | `zh` | 简体原创轻小说大站（`book.sfacg.com`），支持按题材/人气/最新/完结筛选、关键词搜索、分卷目录与免费章节正文排版，VIP 章节支持 WebView 登录后阅读 |
| <img src="src/zh/piaotia/res/mipmap-xxxhdpi/ic_launcher.png" width="32"/> | **飘天文学** | `zh` | 老牌简体网文全站（`piaotia.com`），涵盖玄幻/武侠/都市/历史/科幻/同人等全部分类与点击/推荐榜、GBK 完整解码、直连无 CF 挑战 |
| <img src="src/zh/quanben/res/mipmap-xxxhdpi/ic_launcher.png" width="32"/> | **全本小说网** | `zh` | 简体完本小说库（`quanben.io`），支持 18 大分类、关键词全文检索、自动展开完整长篇目录，正文干净无广告 |
| <img src="src/zh/faloo/res/mipmap-xxxhdpi/ic_launcher.png" width="32"/> | **飞卢小说网** | `zh` | 同人/二次元轻小说与脑洞爽文站（`b.faloo.com`），支持按题材分类、最新更新、关键词搜索与免费章节完整排版 |
| <img src="src/ja/syosetu/res/mipmap-xxxhdpi/ic_launcher.png" width="32"/> | **小説家になろう** | `ja` | 对接官方 Narou API（排行/最新/N 码直达/全题材筛选）、长篇多页目录翻页、短篇支持、振假名显示开关、以及**自动生成精美封面** |
| <img src="src/ja/kakuyomu/res/mipmap-xxxhdpi/ic_launcher.png" width="32"/> | **カクヨム (Kakuyomu)** | `ja` | 角川旗下主力日轻投稿平台（`kakuyomu.jp`），基于 `__NEXT_DATA__` 解析榜单/分类/搜索/分章目录、振假名开关、无 CF 直连 |
| <img src="src/ja/alphapolis/res/mipmap-xxxhdpi/ic_launcher.png" width="32"/> | **アルファポリス (AlphaPolis)** | `ja` | 日本知名轻小说出版社与投稿平台（`alphapolis.co.jp`），支持人气/更新/搜索、自动获取 XSRF 令牌加载完整免费章节正文、振假名开关 |
| <img src="src/ja/noveldays/res/mipmap-xxxhdpi/ic_launcher.png" width="32"/> | **NOVEL DAYS** | `ja` | 讲谈社旗下轻小说平台（`novel.daysneo.com`），支持原版封面缩略图、分类/完结筛选、关键词搜索、振假名开关、无 CF 直连 |

---

## Tachimanga 安装方法

1. 打开 iPhone / iPad 上的 **Tachimanga**；
2. 进入 **浏览 (Browse) → 插件 (Extensions) → 插件仓库 (Extension Repositories)**；
3. 点击右上角 **`+`**，粘贴下方仓库索引链接并确认：

   **GitHub 官方源地址：**
   ```text
   https://raw.githubusercontent.com/Tarcies17/Tach-novels/repo/index.min.json
   ```

   **国内加速镜像（如 iOS 直连 GitHub 较慢可使用此地址）：**
   ```text
   https://cdn.jsdelivr.net/gh/Tarcies17/Tach-novels@repo/index.min.json
   ```
4. 回到 **插件** 列表下拉刷新，找到所需轻小说源点击 **安装** 即可！

---

## 阅读排版设置（全部支持实时生效）

在 Tachimanga 中点击对应插件的 **设置（齿轮图标）**，可自由定制：

- **阅读背景主题**：米白纸张（护眼默认）、纯白日间、豆沙护眼绿、深灰夜间、纯黑 OLED
- **正文字号大小**：36px / 44px（推荐） / 52px / 60px / 68px
- **行间距**：紧凑 1.42x / 舒适 1.62x / 宽松 1.85x
- **页面比例**：手机竖屏 (1080×1920) / 手机长页 (1080×2340) / iPad 宽屏 (1440×1920)
- **渲染字体**：默认首次阅读自动下载并缓存开源 **霞鹜文楷轻便版 (LXGW WenKai Lite)**（覆盖简繁中文与日文假名汉字），也支持切换中黑或填写自定义 `.ttf` 字体直链
- **排版细节**：段首自动缩进两格、中文标点避头尾禁则（Kinsoku）、页眉章节名与底部进度条开关

> **提示**：
> - **轻小说文库 / Hikarinagi / 部分 ESJ 章节** 需要账号登录或通过 Cloudflare 验证时，只需在 Tachimanga 中点击右上角 **WebView（浏览器图标）** 登录一次，Cookie 会自动同步生效。
> - 修改主题或字号后，如果当前已缓存页面未立刻变化，向下轻拉刷新章节页面即可按新样式重新排版。

---

## 本地构建

```bash
# 运行纯 Kotlin 渲染器单元测试（生成示例 PNG 至 lib/novel-renderer/build/test-pngs/）
./gradlew :lib:novel-renderer:test

# 编译全部 14 个签名正式版 APK
./gradlew :ext-bilinovel:assembleRelease :ext-biliwenku:assembleRelease :ext-wowenku:assembleRelease :ext-wenku8:assembleRelease :ext-esjzone:assembleRelease :ext-hikarinagi:assembleRelease :ext-sfacg:assembleRelease :ext-piaotia:assembleRelease :ext-quanben:assembleRelease :ext-faloo:assembleRelease :ext-syosetu:assembleRelease :ext-kakuyomu:assembleRelease :ext-alphapolis:assembleRelease :ext-noveldays:assembleRelease

# 生成 repo/ 目录（apk/, icon/, index.min.json, index.json, index.html）
python scripts/generate_repo.py
```
