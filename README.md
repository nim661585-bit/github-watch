# GitHub 手表端

把 GitHub 塞进一块圆形表盘：未读通知、PR/Issue 待办、贡献热力图、仓库动态与「我的库」。

仓库里有两种形态：

- **原生 Wear OS 应用（2.0.4，推荐）**：纯 Android 原生实现，界面由 Canvas 直接绘制，不加载任何网页、不含 WebView，直连 `api.github.com`，装到手表上独立运行。
- 早期网页版（PWA）与 WebView 壳：保留在仓库里作为网页/浏览器形态，见文末「网页版」。

![原生界面预览](wear/preview-grid.png)

## 仓库与永久自动发布

- 仓库：https://github.com/nim661585-bit/github-watch
- Releases（APK 下载）：https://github.com/nim661585-bit/github-watch/releases
- **不依赖任何个人令牌**：发布全程使用 GitHub Actions 每次运行自动签发的内置 `GITHUB_TOKEN`，不会过期，也不需要每年重新申请 PAT。
- **触发方式**：推送到 `main`（改动 `wear/**`、`android/**`、`scripts/**` 或工作流本身）、每周一 03:00 UTC 定时巡检、或在 Actions 页面手动 `Run workflow`（可勾选强制重发当前版本）。
- **自动定版本**（`scripts/next-release.sh`）：
  - 源码（`wear/src`、`wear/res`、`AndroidManifest.xml`、`build.sh`）相对最新 tag 有改动 → 自动把补丁号 +1、`VER_CODE` +1，提交 `chore(release): vX.Y.Z` 回 `main`，再构建并发布新 Release；
  - `wear/build.sh` 里手动把 `VER_NAME` 改成新 minor/major（对应 tag 不存在）→ 按你写的版本发布；
  - 只改了文档等非源码文件 → 跳过构建，不产生空版本。
- 工作流：`.github/workflows/release.yml`，产物挂在 `vX.Y.Z` Release 的 `GitHubWatch-X.Y.Z.apk`。
- **蓝奏云自动上传（国内加速备用源）**：配置仓库 Secret `LZ_COOKIE` 后，每次自动发布都会把 APK 同步上传到蓝奏云，并把分享链接/提取码写进 Release 说明。未配置 Secret 或蓝奏云风控失败时自动跳过，不影响 GitHub Release 发布。可选 Secret `LZ_FOLDER_ID` 指定上传目录（默认根目录）。
  - Cookie 获取：浏览器登录 `https://pc.woozooo.com/`，按 F12 → Application → Cookies，复制完整 Cookie 字符串（必须含 `ylogin` 与 `phpdisk_info`），保存到仓库 Settings → Secrets and variables → Actions → New repository secret，名称 `LZ_COOKIE`。Cookie 过期后重新复制更新即可。
  - 上传脚本 `scripts/upload_lanzou.py` 使用第三方库 `lanzou-api`（蓝奏云无官方 API），凭据只从环境变量读取，绝不写入代码或日志。

## 在线下载

- 下载页：https://a2d6323a27a697201.app.workbuddy.host/?sharecode=JQ5245IG5Z
- APK 直链：https://a2d6323a27a697201.app.workbuddy.host/GitHubWatch-2.0.0.apk?sharecode=JQ5245IG5Z （响应头为 `application/vnd.android.package-archive`）
- 网页版体验：https://a2d6323a27a697201.app.workbuddy.host/web/?sharecode=JQ5245IG5Z

> 两条链接都必须带 `?sharecode=...`，它是访问凭据，去掉会返回 403。

## 原生 Wear OS APK

已构建好的安装包：`dist/GitHubWatch-2.0.4.apk`（123,871 字节，SHA-256 `502a09b25e009cd0294960492903fedb33714b3f2af2da2af3469eb6facccf76`，即 Actions 构建的 v2.0.4 Release 附件）。

| 项 | 值 |
| --- | --- |
| 包名 | `cn.ghwatch.app`（与 1.x 相同，可直接覆盖升级） |
| 版本 | 2.0.4（versionCode 6） |
| 兼容 | Android 8.0+ / Wear OS 2+（minSdk 26），targetSdk 34 |
| 权限 | `INTERNET`、`REQUEST_INSTALL_PACKAGES`（仅用于安装自身更新） |
| 体积 | 约 115 KB，无 assets/www，无 WebView |
| 签名 | v1 + v2 + v3，本地测试密钥 `wear/keystore.jks` |

**安装**

```bash
adb install -r dist/GitHubWatch-2.0.4.apk
# 或把 APK 传到手表/手机上点开安装（需允许「未知来源」）
```

Wear OS 手表用 `adb install` 或手表的「开发者选项 → ADB 调试」装即可；手表独立运行，不需要手机端配合，也不需要先装浏览器。

**第一次用**

打开后是原生登录页：

1. 在手机上生成 Personal Access Token（Classic，勾选 `repo`、`notifications`），复制；
2. 在手表登录页的输入框里长按粘贴（会调起手表输入法/剪贴板同步），点「连接 GitHub」；
3. 不想登录可以直接点「看演示数据」体验全部页面，或点「改用公开只读」输入用户名看公开动态。

也可以用 adb 直接把 Token 塞进去，省去手表打字：

```bash
adb shell am start -n cn.ghwatch.app/.MainActivity --es token ghp_xxxxxxxx
```

Token 只保存在手表本机的 `SharedPreferences` 里，应用直接向 `api.github.com` 发 HTTPS 请求，不经过任何中间服务器。

**应用内自动更新（永久可用）**

- 不需要 Token：直接读取公开的 `GET /repos/nim661585-bit/github-watch/releases/latest`，所以未登录、演示模式也能检查。
- 启动时自动检查（6 小时内不重复；概览页底部「检查更新」可手动触发），发现比当前 `versionName` 更新的版本后，自动在后台把 Release 里的 APK 下载到应用缓存目录，并用 Release 提供的 `sha256` 摘要校验，摘要不符直接丢弃。
- 下载完成后概览页出现「新版本 vX.Y.Z 已下载」卡片和「立即安装」按钮，点击后调用系统 `PackageInstaller` 弹出安装确认；首次会引导到系统「允许安装未知应用」页面，授权返回后自动继续安装。装完直接覆盖升级，本地登录态与缓存保留。
- **双下载源**：优先从 GitHub Release 附件下载；若 GitHub 下载失败（网络不通/超时/校验不符），且 Release 说明中带有蓝奏云备用链接，则自动解析蓝奏云分享页直链改从蓝奏云下载（国内速度更快），两个来源都经过同一 SHA-256 校验，摘要不符直接丢弃。蓝奏云解析由 `Lanzou.java` 实现（含提取码与反爬 Cookie 处理），仅作兜底，页面改版时不影响 GitHub 主源。
- 更新包与安装逻辑在 `Updater.java` / `MainActivity.java` / `Lanzou.java`，只看 GitHub Release 与蓝奏云，不依赖任何自己的服务器或会过期的密钥。

**需要的权限**

- Classic Token：勾选 `repo`、`notifications`（只读场景可只勾 `public_repo` + `notifications`，但私有仓库与私有通知会看不到）
- Fine-grained Token：Repository access 选 All repositories，权限给 `Issues: Read`、`Pull requests: Read`、`Contents: Read`、`Metadata: Read`；通知读取需要 classic token 的 `notifications` 范围

## 页面与操作

| 页 | 内容 |
| --- | --- |
| 概览 | 未读通知圆环（点一下进通知页）+ 待办数 / 连续贡献天数 / 半年贡献总数（可点） |
| 通知 | 未读列表；点开浮层可「标为已读」或「在 GitHub 打开」；列表底部支持「全部标为已读」 |
| 待办 | 三段分栏：指派给我 / 待我评审 / 我创建；详情浮层会拉取 Issue/PR 正文 |
| 贡献 | 近半年 26 周热力图（GitHub 同款四级配色）、当前连续、最长连续、最近 7 天柱状 |
| 动态 | 最近公开事件时间线 + Star 仓库两个分栏 |
| 我的库 | 按最近推送排序的仓库，带语言色点、Star 数、私有标记 |

**手表上的操作**

- 左右滑动切换 6 个页面；点底部圆点直达
- 上下拖动滚动当前列表；转动表冠 / 滚轮同样滚动
- 详情浮层：点顶部 `×`、下滑或左右滑关闭；点「在 GitHub 打开」交给系统浏览器
- 右上角刷新按钮立即同步；前台时每 2 分钟自动同步
- 返回键：先关浮层 → 再回概览 → 最后退出

## 原生实现要点

- 单 Activity（`MainActivity`）+ 一个自绘 View（`WatchView`），全部界面用 `Canvas` 绘制（`StaticLayout` 排版中文换行），没有布局 XML、没有 WebView、没有第三方库
- 设计稿坐标系是 400×400 的圆，按屏幕尺寸等比缩放，圆形表盘做 `clipPath` 圆形裁切；方形表盘自动改用圆角矩形
- 网络层 `Api` 用 `HttpURLConnection` 并发拉取通知、三段搜索、GraphQL 贡献日历、事件、Star、仓库；写操作（标已读/全部已读）与正文读取走同一套客户端
- 最近一次同步结果序列化为 JSON 存进 `SharedPreferences`，冷启动先显示缓存再后台刷新，断网也能看上次的数据
- 数据模型与演示数据在 `Models` / `Demo`，本地存储在 `Store`，状态在 `State`

## 重新构建

```bash
# 需要 JDK 17+，以及 Android SDK 的 build-tools;34.0.0 与 platforms;android-34
ANDROID_HOME=/path/to/android-sdk ./wear/build.sh
# 可选：指定 org.json 编译用 jar（默认读取本地缓存路径）
JSON_JAR=/path/to/json.jar ANDROID_HOME=/path/to/sdk ./wear/build.sh
```

脚本走 `aapt2 → javac → d8 → zipalign → apksigner`，不依赖 Gradle 与 Android Studio。`wear/keystore.jks`（口令均为 `android`）只用于本地测试签名，正式发布请换成自己的密钥，否则无法覆盖升级。

## 文件结构

```
github-watch/
├─ wear/                      原生 Wear OS 工程（2.0.4）
│  ├─ AndroidManifest.xml     INTERNET + 安装自身更新权限，声明 wearable standalone
│  ├─ src/cn/ghwatch/app/
│  │  ├─ MainActivity.java    生命周期、输入框、后台线程与 Host 回调
│  │  ├─ WatchView.java       自绘界面：6 个页面、浮层、手势、滚动与动效
│  │  ├─ Api.java             GitHub REST / GraphQL 客户端
│  │  ├─ Models.java          数据模型 + 缓存 JSON 序列化
│  │  ├─ Demo.java            内置演示数据（含近半年贡献日历）
│  │  ├─ Store.java           SharedPreferences 存储
│  │  ├─ Updater.java         应用内自动更新：检查 Release、双源下载并校验 SHA-256
│  │  ├─ Lanzou.java          蓝奏云分享页直链解析（备用下载源）
│  │  └─ State.java           运行状态（含更新状态与当前版本号）
│  ├─ res/                    主题、颜色、字符串、自适应图标
│  ├─ build.sh                一键构建脚本（无 Gradle）
│  ├─ keystore.jks            本地测试签名密钥
│  └─ preview-grid.png        原生界面渲染预览
├─ scripts/next-release.sh    CI 版本计算：自动递增补丁号并提交回 main
├─ scripts/upload_lanzou.py   CI 蓝奏云上传：Cookie 登录并输出分享链接
├─ .github/workflows/release.yml  永久自动构建发布 + 每周巡检 + 手动触发
├─ dist/GitHubWatch-2.0.4.apk 当前原生安装包（与 v2.0.4 Release 附件一致）
├─ legacy-webview/            旧版 WebView 壳 APK（1.0.0，已不推荐）
├─ index.html / styles.css / app.js / manifest.webmanifest / sw.js / icons/   网页版（PWA）
└─ android/                   旧版 WebView 壳工程（1.0.0）
```

## 验证情况

- 原生界面：沙箱没有 KVM，跑不了 Android 模拟器，所以另外用 AWT 垫片实现了最小 Android 图形层，在桌面 JVM 上真实渲染 `WatchView`，逐页检查了概览 / 通知 / 待办 / 贡献 / 动态 / 我的库 / 三类浮层 / 登录页（含报错态、公开只读态），并模拟点击和拖动验证了切页、滚动、打开/关闭浮层
- 数据层：用本地模拟的 GitHub 服务（含 GraphQL 贡献日历、搜索、通知、事件、Star、仓库）跑通了 Token 模式全链路解析，以及 `markRead`、`markAllRead`、`fetchBody`；同时用真实 `api.github.com` 验证了公开模式请求与 401 处理
- 自动更新：用 AWT 垫片渲染了概览页的 6 种更新状态（待检查 / 检查中 / 下载进度 / 已下载可安装 / 失败重试 / 已是最新）逐张检查排版；给 `Updater` 写了 JVM 测试，覆盖版本号比较、真实访问 GitHub Release、下载 APK 并校验 SHA-256、重启后恢复已下载更新、已是最新提示
- 发布脚本：在带裸仓库的临时克隆里实测了源码改动自动升补丁号、仅文档改动跳过、`FORCE` 强制重发、手动改 minor 版本、跳过已占用 tag 等场景
- 蓝奏云备用源：给 `Lanzou.java` 写了 JVM 测试，反爬算法与 `lanzou-api` 输出逐字一致，覆盖无密码 / 有密码提取码 / 反爬 Cookie 三种分享页解析；并用本地 HTTP 服务端到端验证了「GitHub 主源返回 503 → 自动切蓝奏云 → 下载 APK → SHA-256 校验通过」的完整链路（真实蓝奏云上传由 Actions 在配置了 `LZ_COOKIE` 后自动执行，且已实测下载到的 APK 与 GitHub Release 附件 SHA-256 一致；蓝奏云海外 IP 偶发风控时该步骤自动跳过，不影响 GitHub 下载）
- 安装包：`aapt2 badging` 确认包名 / 版本 / 权限 / 启动 Activity 正确，dex 中无任何 `WebView` 引用、包内无 assets 资源，`apksigner verify` 签名校验通过
- 尚未做的是真机点击验证：实际输入法粘贴、系统浏览器跳转、表冠灵敏度、系统安装确认弹窗这几项依赖真机，装到手表后如果遇到问题告诉我现象即可调整

## 已知边界

- 匿名公开模式受 60 次/小时配额限制，容易触发 403 限流提示
- GitHub 搜索接口（待办三段）每分钟 30 次，正常使用不会碰到
- 贡献日历走 GraphQL，公开模式无法读取
- 通知「标为已读」会真实修改账号状态，不可撤销
- 部分国产安卓手表（HarmonyOS / 非 Wear OS 系统）无法安装标准 APK，本工程面向 Wear OS / 标准 Android

## 网页版（PWA）

保留早期零依赖网页实现，可在电脑或手机浏览器里体验：

```bash
cd github-watch
python3 -m http.server 8080
# 浏览器访问 http://localhost:8080
```

`manifest.webmanifest` + `sw.js` 已就绪，用 `localhost` 或 HTTPS 打开后可「安装应用 / 添加到主屏幕」。三种数据模式（演示 / Token / 公开只读）与原生版一致；差异是网页版额外支持键盘 `1`–`6`、`←` `→`、`Esc` 与滚轮横向翻页。
