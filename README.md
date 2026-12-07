# DeepTutor 移动端（Android）

把 [DeepTutor](https://github.com/HKUDS/DeepTutor)（HKUDS，v1.7.5，Apache-2.0）装到安卓手机上用的**移动客户端**。

> 本 App 是**非官方社区客户端**，不是 HKUDS 官方发布物。

---

## 1. 先说清楚一件事：为什么是"客户端"而不是"手机内置全套"

DeepTutor 的 macOS / Windows / Linux 桌面版是 **Electron 壳 + 内置运行时**：壳负责窗口，
里面打包了 Python 3.12、Node 22 和 Next.js 的 standalone 构建，启动时在本机回环地址起
后端（FastAPI）+ 前端（Next.js），再用窗口加载 Web UI。

Android 上无法等价复制这条路：

| 需要的东西 | 桌面版怎么做 | Android 上的现实 |
|---|---|---|
| Python 后端（FastAPI + LlamaIndex + 各家 SDK） | 打包 CPython 解释器 | 没有官方 Android ABI 的完整 CPython 发行版和依赖轮子；即便用 Chaquopy/Termux，重依赖与模型体积也远超手机 App 合理范围 |
| 前端（Next.js standalone，需要 Node 服务端） | 打包 Node 22 | Android 没有可嵌入的 Node 运行时（nodejs-mobile 已停止维护且跑不动这套构建） |
| 推理与索引算力 | 桌面 CPU/GPU | 手机端不现实 |

所以本项目的定位是：**手机上用的交互端**，把 DeepTutor 自己就有的**移动端响应式 Web 界面**
（源码里 `web/hooks/useDevice.ts` 以 768 / 1024 为断点，`max-md:` 类处理手机布局）装进一个
原生壳里，并补上 Web 浏览器给不了手机 App 的东西：常驻图标、地址记忆、连接失败的原生兜底页、
拍照上传、下载落盘、返回键导航。

**结论**：需要一台跑着 DeepTutor 的电脑（或服务器 / Docker / 也可用 Termux 在手机本机跑，
见 `docs/04`），手机负责用。

---

## 2. 五分钟上手

1. **电脑上启动 DeepTutor**（默认端口 3782）：
   ```bash
   deeptutor start
   ```
   或 Docker：
   ```bash
   docker run --rm --name deeptutor -p 3782:3782 -v deeptutor-data:/app/data ghcr.io/hkuds/deeptutor:latest
   ```
2. **查电脑的局域网地址**（Windows）：
   ```powershell
   .\tools\lan-ip.ps1
   ```
   输出形如 `http://192.168.0.117:3782`。
3. **装 App**：把 `dist/DeepTutor-Mobile-v1.1.0.apk` 传到手机（数据线 / 微信文件传输 / 网盘均可），
   点击安装，允许"安装未知来源应用"。
4. **填写地址** → 点「测试连接」→ 看到绿色的 `连接成功：HTTP 200 · xx ms` → 点「保存并连接」。

详细步骤见 [`docs/01-服务端准备.md`](docs/01-服务端准备.md)、[`docs/02-安装与连接.md`](docs/02-安装与连接.md)。

---

## 3. 能力清单（这一版真实做了什么）

**连接**
- 首次启动的连接向导：地址自动规范化（`192.168.1.10:3782` → `http://192.168.1.10:3782`）、记忆上次地址。
- 「测试连接」不是 ping，而是**分层诊断**：先打 `/health/live`，再退回首页；能区分
  *DNS 失败 / 连接被拒 / 超时 / TLS 失败 / 打到了后端 API 端口（应填 3782）/ 能访问但不像 DeepTutor*，
  并给出对应处置建议（含"localhost 在手机上指手机自己"这类最常见的误填）。
- 可选「信任自签名 HTTPS 证书」（默认关闭，仅对自建服务器有意义）。

**浏览**
- 复用 DeepTutor 自带移动布局；关闭双指缩放以免输入框与抽屉错位；`adjustResize` 保证键盘弹出时输入框不被遮挡。
- 旋转屏幕不重载页面（`configChanges`）。
- 返回键：网页内后退 → 连续两次才退出 App。
- 右上角悬浮「⋮」菜单：刷新 / 回到首页 / 服务地址… / 在浏览器中打开（打开的是**当前页**）/ 关于。

**上传与下载**
- 文件选择器支持多选与 `accept` 类型；额外挂一个**拍照**入口（网课作业最常见的输入方式）。
- 下载走系统 `DownloadManager`：落盘到 `下载/DeepTutor/`，带上 Cookie（受权下载不会 401），有完成通知。

**兜底**
- 加载失败显示原生错误页（不是浏览器的"无法访问此网站"）：按错误码给出原因 + 重试 + 改地址 + 用浏览器打开。
- 后端还在启动（HTTP 503）单独提示，不误报成"地址错了"。

**刻意没做**（避免带进第三方依赖或引入不可控行为）
- 没有 AndroidX / Kotlin / 任何网络或 UI 库：全工程 0 依赖，APK 210 KB。
- 不做证书固定、不做后台常驻服务、不申请联系人/定位/存储等与用途无关的权限（只有 `INTERNET` 与 `ACCESS_NETWORK_STATE`）。
- 不申请录音权限 → 语音输入在 App 内不可用（详见下方"边界"与 `docs/03` 第 4 节）。

### 边界：明文 HTTP 下哪些 Web 能力会没有

局域网直连是 `http://<电脑IP>:3782`，属不安全上下文。逐项核对过 DeepTutor 前端源码：

- **复制按钮可用** —— `web/lib/clipboard.ts` 为局域网 http 专门保留了 `execCommand("copy")` 兜底。
- **语音输入不可用** —— `useVoiceRecorder` 依赖 `getUserMedia`，该 API 要求安全上下文；需 HTTPS 或 Termux 本机（`127.0.0.1`）才可用。
- **阅读资料重复检测降级** —— `crypto.subtle` 在 http 下不存在，代码已判空并退回按文件名比对。
- Service Worker 同样不可用，但 DeepTutor 当前不依赖它。


---

## 4. 构建

**已验证路径**（本机无 Android Studio，用它构建的产物就是 `dist/` 里的 APK）：

```powershell
.\build-apk.ps1 -SdkRoot "C:\path\to\android-sdk"
```

只用 aapt2 / d8 / zipalign / apksigner + javac，不依赖 Gradle。前置：JDK 17、
Android SDK 的 build-tools 与 platforms（android-34），细节与排错见
[`docs/05-构建与二次开发.md`](docs/05-构建与二次开发.md)。

> 脚本文件是 **UTF-8 with BOM**：Windows PowerShell 5.1 若无 BOM 会按 GBK 解析中文注释而报错。
> 用编辑器改完请保持该编码。

`settings.gradle.kts` / `build.gradle.kts` / `app/build.gradle.kts` 也一并提供，便于用
Android Studio 打开；**这套 Gradle 配置未在本次环境构建验证**（本机无 Gradle/AGP 缓存）。

---

## 5. 验证情况（截至本次交付）

已实际执行：

- `aapt2 link` / `javac` / `d8` / `zipalign` / `apksigner` 全链路构建成功，产物
  `dist/DeepTutor-Mobile-v1.1.0.apk`（226.5 KB，231,939 字节，versionCode 4 / versionName 1.1.0），
  SHA-256 = `26FBCC75C4CB1E97AB8B515AC719BCB8DFF2D674D6E7DE2398BF6DFD1F751829`。
- 签名：`apksigner verify --min-sdk-version 21 --max-sdk-version 34` →
  **v1 / v2 / v3 全部 `true`**（注意：不指定 `--min-sdk-version` 时 apksigner 只按 APK 自身
  minSdk 29 汇报 v3，会误以为 v1/v2 缺失。v3.1 不存在属预期：只有轮换密钥才会写 v3.1）。
- 独立交叉校验（`tools/verify_apk.py`，不采信 apksigner 的结论）：ZIP 完整性 OK、32 个条目、
  `classes.dex` 魔数 `dex\n039`、v1 摘要 29/29 全部匹配、`SF` 与 `MANIFEST.MF` 摘要一致、
  APK Signing Block 解析出 `0x7109871a`(v2) 与 `0xf05368c0`(v3) 两个签名对。
- `aapt2 dump xmltree AndroidManifest.xml`：包名 `com.deeptutor.mobile`、minSdk 29 /
  targetSdk 34、单 Activity 且 `exported=true`、`windowSoftInputMode=adjustResize`（0x10）、
  `configChanges` 覆盖屏幕旋转。
- `dexdump`：23 个类全部就位（MainActivity 及其内部客户端类、ServerProfile、ConnectionProbe、R）。

**未验证（必须说明）**：本机没有安卓设备也没有模拟器，**App 未做真机/模拟器运行验证**。
因此以下属"静态可证"而非"运行可证"：界面在真实分辨率下的观感、WebView 与 DeepTutor
前端在手机上的实际交互（下拉、长按选词、SSE 流式输出表现）、拍照上传的机型差异、
各厂商 ROM 对后台 WebView 的回收策略。装机后若遇到问题，`docs/03-常见问题.md` 给出了
逐项排查路径。

---

## 6. 目录

```
DeepTutor-Android/
  dist/DeepTutor-Mobile-v1.1.0.apk   # 成品
  app/src/main/                      # 源码（Manifest + Java + res）
  build-apk.ps1                      # 免 Gradle 构建脚本（已验证）
  keystore/deeptutor-release.jks     # 自签名密钥（口令见 docs/05）
  tools/gen_icons.py                 # 由官方 logo 生成启动图标
  tools/lan-ip.ps1                   # 打印可填入手机的局域网地址
  tools/verify_apk.py                # APK 独立校验（不依赖 apksigner 结论）
  docs/                              # 中文文档
    00-DeepTutor架构速读.md           # 源码精读：三层结构、端口、移动布局、桌面壳为何不能照抄
    01-服务端准备.md  02-安装与连接.md  03-常见问题.md
    04-手机本机运行-Termux.md  05-构建与二次开发.md
    06-NAS部署.md                     # 群晖/QNAP/通用 NAS
    07-极空间Z4部署.md                 # 极空间 Z4（ZOS）专项：真实路径、Compose 字段限制、M.2 迁移
    08-外网访问.md                     # 出门也能用：通道选型（Tailscale/CF 隧道）、SSE 陷阱、安全清单
    09-单APK方案评估.md                # 「App+本机部署」能否合并成一个 APK：W^X 限制与三条路线
    10-单APK构建与调试.md              # 方案 B 的骨架、风险登记表、真机联调步骤
  deploy/nas/
    docker-compose.yml               # 通用 NAS（群晖/QNAP）：只开 3782、8001 仅本机、PUID/PGID
    zspace-z4-compose.yml            # 极空间 Z4 推荐版：绝对路径 /sataN、无 command、不暴露 8001
    zspace-z4-compose-minimal.yml    # 极空间兜底版：老固件只认最小字段时用
  deploy/termux/
    setup-deeptutor.sh               # 手机本机部署（Termux + proot Debian，分级安装）
  deploy/single-apk/
    build-rootfs-inner.sh            # 在 arm64 Debian 容器里造 rootfs.tar.gz + sha256
    fetch-binaries.sh                # 取/编译 libproot.so 与 libtermuxexec.so
    build-apk-linux.sh               # Linux/CI 构建（带 assets 与 jniLibs）
    github-workflow.yml              # 复制到 .github/workflows/ 即可跑
```

## 6.1 版本记录

- **v1.1.0**：加入「内置运行时（方案 B）」骨架——`TarGz` 解包器（已桌面 JVM 实测）、
  `EmbeddedRuntime` 启动编排、前台服务保活、向导里的内置运行时卡片，以及
  `deploy/single-apk/` 的 rootfs 构建与 CI 骨架。**未内置 rootfs 的普通包点该卡片会提示"未内置"**，
  不影响连接远程服务（详见 `docs/10`）。

- **v1.0.2**：连接向导新增「在本机运行」区——一键复制 Termux 启动命令、直接拉起 Termux、
  探测 `127.0.0.1:3782` 是否已就绪。把 App 与手机本机部署串起来（见 `docs/09` 方案 A）。
- **v1.0.1**：修正连接自检对 `127.0.0.1` 的误报——服务真的跑在手机本机（Termux 方案）时，
  只有当"连不上"才提示"localhost 指手机自己"，不再在连接成功时也弹出这条警告。
  配合 `docs/04` 的手机本机部署使用。
- **v1.0.0**：首个版本。

## 6.2 单 APK（内置运行时）已构建成功

方案 B 的产物已经由 GitHub Actions 打出并逐项验过，**不依赖 NAS、不依赖电脑、不装 Termux**。

| 项 | 值 |
|---|---|
| 成品 | `dist/DeepTutor-Mobile-SINGLE-APK-v1.1.0.apk` |
| 体积 | **309.9 MB**（325,004,135 字节） |
| APK SHA-256 | `05FCE01323ACC3424181E278F69C0463EFE58E1BC16CBC4FDC793CF493F7E902` |
| 内置 rootfs | Debian bookworm + Python 3.11 + Node 22 + `deeptutor[server,providers,web]` 1.7.5 |
| rootfs tar.gz | 324,618,952 字节，sha256 `030bf0f8f19a10bf1ca66237a1e93360da529ab7152abd61bfd66e70a0c64a5d` |
| 打包的二进制 | `lib/arm64-v8a/libproot.so`（295,928 B）、`libprootloader.so`（18,136 B）、`libtermuxexec.so` |
| CI 记录 | [run 47721996941](https://github.com/thoughtreed/Deeptutor2/actions/runs/47721996941)（成功，6 分 37 秒） |

**手机上的用法**（三步）：

1. 侧载安装这个 APK（309.9 MB，允许"安装未知来源"）；
2. 打开 App → 连接向导底部「内置运行时（实验性）」→ **初始化运行时**（解压 310 MB → 约 1.2–1.5 GB，1–3 分钟）；
3. **启动内置服务**（前台服务，通知栏可见）→ 地址填 `http://127.0.0.1:3782`。

**已验证**：CI 全链路（arm64 rootfs 构建 → Termux deb 取 proot/loader → APK 打包 → 签名 → 上传）成功；
产物结构、rootfs 校验和三方一致、`libproot.so` 字节数与官方 deb 完全吻合、`extractNativeLibs=true`、
`compileSdk=34`、签名 v1/v2/v3 全 true。

**尚未验证**：真机运行。proot 在 `nativeLibraryDir` 能否 exec、loader 路径是否被正确采用、
ptrace 是否被 ROM 拦截、内存峰值——只能在手机上用 `adb logcat -s DeepTutorEmbedded` 确认（风险清单见 `docs/10`）。

## 7. 许可与归属

- 本客户端源码随 DeepTutor 生态以 **Apache-2.0** 提供；启动图标由 DeepTutor 官方
  `web/public/brand/color-logo.png` 生成，版权归 HKUDS/DeepTutor 作者。
- 本 App 不含任何模型、API Key 或用户数据；所有内容来自你自己填写的服务端。
