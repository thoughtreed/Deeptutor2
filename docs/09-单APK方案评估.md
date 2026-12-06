# 09 「App + 本机部署」能不能合并成一个 APK

## 1. 结论

**技术上能，但有三种做法，成本差一个数量级。** 决定成败的不是"能不能跑 Python"，
而是 Android 从 10 开始的一条内核级限制。

| 方案 | 形态 | 体积 | 可行性 | 我能在这台机器上验证吗 |
|---|---|---|---|---|
| **A. 联动**（推荐） | 1 个 APK + Termux，App 里一键复制命令/跳到 Termux/检测状态 | +0 MB | ✅ 现在就能交付 | 能（编译+静态审查） |
| **B. 单 APK 内嵌 Linux 用户态** | 真·一个 APK：内置 proot + Debian 根文件系统 | **1–3 GB** | ⚠️ 有先例，工程量最大 | ❌ 需要真机 + NDK |
| C. Chaquopy 内嵌 Python | 原生 UI + 嵌入式 CPython | ~300 MB | ❌ 不推荐 | ❌ |

---

## 2. 硬约束：Android 10 的 W^X（这条决定了 B 怎么做）

Android 10（API 29）起，**targetSdk ≥ 29 的应用不能 exec 自己私有目录里的文件**——
SELinux 的 `untrusted_app` 域对 `/data/data/<pkg>` 是 noexec。这一条正是 Termux 长期
把 `targetSdkVersion` 压在 28 的原因（[termux-app#5185](https://github.com/termux/termux-app/issues/5185)）。

所以"把 Debian 解压到应用目录再执行里面的 python/node"默认是**跑不起来**的。绕过去有两条成熟路子：

1. **nativeLibraryDir 技巧**：把可执行文件命名成 `jniLibs/arm64-v8a/libxxx.so`，系统安装时会把它
   放到 `nativeLibraryDir` 并**自带可执行权限**，用 `ProcessBuilder` 直接调，不需要 JNI。
   多个项目这么做（[示例](https://github.com/helldez/bigmoeonedge)、[loaders](https://github.com/itsnnka/nethunter-rootless-app)）。
2. **system linker 技巧**：用 `/system/bin/linker64` 去加载 ELF，SELinux 看到的是
   `system_linker_exec` 而不是 `app_data_file`，于是放行（Termux 的 `termux-exec` 就是这么做的）。

**关键点**：proot 本身可以用技巧 1 启动，但它派生的**客户机二进制（/usr/bin/python3 等）
仍然躺在 app 私有目录里**，还需要一层 loader 包装（技巧 2 或自带的 libloader.so）。
这是方案 B 最硬的工程量所在，也是"NetHunter Rootless 能在无 root 的 Android 10+ 上跑 Kali"的
同一套技术（[参考](https://github.com/itsnnka/nethunter-rootless-app)）。

---

## 3. 方案 A：一个 APK + Termux（推荐，已落地）

**做法**：App 里增加"本机运行"区：

- 「复制启动命令」——把 `bash ~/setup-deeptutor.sh start` 放进剪贴板；
- 「打开 Termux」——直接拉起 Termux（未安装时给出提示）；
- 「检测本机服务」——探测 `http://127.0.0.1:3782`，告诉你服务起没起。

**代价**：仍然要装 Termux 这一个 App。
**收益**：不用记命令、不用找回脚本路径、不用猜服务状态。日常使用体验与"一个 App"差别很小。

如果你愿意再进一步，Termux 还提供 **RUN_COMMAND Intent**，可以让我们的 App **直接命令 Termux 执行**
（真正的一键启动，不用切 App）。两个前提（Termux 官方文档）：

1. Termux 里 `~/.termux/termux.properties` 设置 `allow-external-apps=true`；
2. 我们的 App 声明并获批 `com.termux.permission.RUN_COMMAND`。

这条我没做进 v1.0.2，原因是**必须在真机上验证 extras 约定**，我不想交付一个"看起来能点、
实际不启动"的按钮。要的话我下一版加。

---

## 4. 方案 B：真·单 APK（有先例，但代价明确）

### 4.1 形态

```
APK（约 300–700 MB，压缩后）
├─ assets/rootfs.tar.gz        # Debian arm64 + python3.11 + node22 + deeptutor venv
├─ lib/arm64-v8a/libproot.so   # proot 可执行体（借 nativeLibraryDir 获得 exec 权限）
├─ lib/arm64-v8a/libshim.so    # 客户机 ELF 的 loader 包装（绕过 app_data noexec）
└─ 现有 WebView 前端
```

首次启动：解压 rootfs 到私有目录（1–3 GB，几分钟）→ `proot` 起 `deeptutor start`
→ WebView 加载 `127.0.0.1:3782`。之后每次冷启动约几秒。

### 4.2 必须付出的代价

| 项 | 现实 |
|---|---|
| 体积 | 解压后 **1–3 GB**（估算：Debian 基础 ~300 MB + Python 及依赖 ~700 MB + Node ~100 MB + deeptutor 包与数据）；压缩后仍数百 MB。完全不可能上架应用商店，只能侧载 |
| 首次启动 | 解压 + 校验，几分钟，期间不能杀进程 |
| 构建链 | 需要 **NDK + Linux 构建机**（proot 交叉编译、rootfs 制作、shim 编译） |
| 系统兼容 | 要靠 nativeLibraryDir + loader shim 绕 W^X，不同 ROM 的 SELinux 策略差异要逐个试 |
| 依赖缺口 | `faiss-cpu` / `PyMuPDF` 没有 android ABI 轮子——即便用 proot，也要在 Debian 里装（可行），但**如果哪天想走 Chaquopy 路线就直接没戏** |
| 真机调试 | 必须有设备反复试：proot 权限、SELinux、OOM、厂商后台策略 |

### 4.3 我的判断

**能做，但这不是一次能交付完的活**：它需要一个 Linux 构建环境 + 真机迭代。
在这台机器上我既编不出 arm64 的 proot 与 shim，也无法验证 —— 交付一个 1 GB 的、
没在真机上跑过的 APK，是不负责任的。

如果你确实要这个形态，我建议的推进顺序是：

1. 我先写 **GitHub Actions 构建骨架**（在 ubuntu runner 上做 rootfs、交叉编译 proot、打出 APK）；
2. 你在真机上跑，把 logcat 给我；
3. 按 SELinux/OOM 的真实报错迭代 2–5 轮。

---

## 5. 方案 C：Chaquopy 内嵌 CPython（不推荐）

- `nodejs-mobile` 已停止维护，而 DeepTutor 前端是 Next.js standalone，必须有 Node 跑 `server.js`；
- 没有 Node，就只能**重写整个移动端 UI**去直连 FastAPI（DeepTutor 的 Web 界面是产品本体，重写等于另做一个 App）；
- Chaquopy 的 pip 体系对 `faiss-cpu`、`PyMuPDF` 这类没有 android 轮子的包无解；
- 还需要 Gradle + AGP（本机没有）。

结论：投入产出比最差。

---

## 6. 怎么选

| 你的诉求 | 选 |
|---|---|
| "别让我敲命令、别让我猜服务起没起" | **A**（已做进 v1.0.2） |
| "真的不想装第二个 App" | A + RUN_COMMAND 一键启动（需真机验证） |
| "就要一个 APK，体积无所谓，能侧载" | **B**（需要构建机 + 真机迭代） |
| "希望能上架应用商店" | 都不可能（B 体积超限；无服务器时模型也跑不动） |

补一句现实：**手机跑 DeepTutor 的意义只在"没有第二台设备"时成立**。你有极空间 Z4，
把服务放 NAS、手机只当客户端，性能与稳定性都远好于方案 B。
