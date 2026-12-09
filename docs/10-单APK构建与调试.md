# 10 单 APK（内置运行时）—— 构建骨架与真机调试

> **状态更新**：CI 构建链路已跑通并验证（[run 47721996941](https://github.com/thoughtreed/Deeptutor2/actions/runs/47721996941)），
> 产物 309.9 MB，`libproot.so` 295,928 B / `libprootloader.so` 18,136 B 与 Termux 官方 deb 字节数一致，
> rootfs sha256 三方核对通过。**仍缺的一环是真机运行验证**（第 5 节）。

这是方案 B 的落地说明。**代码与脚本已就位，构建链路已在 CI 验证，但运行链路没有在真机上跑过。**

---

## 1. 已经交付了什么

| 位置 | 内容 | 状态 |
|---|---|---|
| `app/.../embedded/TarGz.java` | tar+gzip 解包器（Android 无 tar API，rootfs 必须自己解） | ✅ **已在桌面 JVM 实测**：目录/文件/中文名/212 字符长路径/相对+绝对符号链接/硬链接，10 条目内容一致 |
| `app/.../embedded/EmbeddedRuntime.java` | assets 校验和解压、proot 启动、就绪轮询、日志、停止 | ⚠️ 编译通过，未真机运行 |
| `app/.../embedded/EmbeddedServerService.java` | 前台服务，保证退后台不被回收 | ⚠️ 同上 |
| `app/src/main/res/layout/activity_main.xml` | 向导里新增「内置运行时（实验性）」卡片 | ⚠️ 渲染未验证 |
| `deploy/single-apk/build-rootfs-inner.sh` | 在 **arm64 Debian 容器**里生成 rootfs.tar.gz + sha256 | ⚠️ 骨架，需 CI 实跑 |
| `deploy/single-apk/fetch-binaries.sh` | 取/编译 `libproot.so` 与 `libtermuxexec.so` | ⚠️ 骨架 |
| `deploy/single-apk/build-apk-linux.sh` | Linux 版构建（带 assets 与 jniLibs） | ⚠️ 骨架，`bash -n` 通过 |
| `deploy/single-apk/github-workflow.yml` | 复制到 `.github/workflows/` 即可跑 | ⚠️ YAML 已解析通过 |

---

## 2. 启动链路

```
App 首次点「初始化运行时」
  └─ 读 assets/rootfs.tar.gz → DigestInputStream(sha256) → GZIP → TarGz.extract → files/rootfs/
     files/rootfs/opt/deeptutor/start.sh   ← 存在即视为已解压
     files/.rootfs-ok                      ← 完成标记
     校验和与 assets/rootfs.sha256 不一致 → 删除半成品并报错（不留坏 rootfs）

点「启动内置服务」→ EmbeddedServerService(前台服务)
  └─ ProcessBuilder 执行 nativeLibraryDir/libproot.so，参数：
       --kill-on-exit --link2symlink -0
       -r files/rootfs -w /root
       -b /dev -b /proc -b /sys -b files/tmp:/tmp
       /usr/bin/env HOME=/root PATH=/opt/node/bin:/opt/deeptutor/bin:...
       /bin/bash /opt/deeptutor/start.sh
     环境：TMPDIR / PROOT_TMP_DIR=files/tmp、PROOT_NO_SECCOMP=1、
           LD_PRELOAD=nativeLibraryDir/libtermuxexec.so（存在时）、
           PROOT_LOADER=files/proot/loader（存在时）
  └─ 轮询 http://127.0.0.1:3782/ 最多 240 s → 就绪后 App 直接加载该地址
```

## 3. 三个硬约束与对应设计

| 约束 | 设计 |
|---|---|
| **Android 10+ 禁止 exec 应用私有目录里的文件**（[termux-app#5185](https://github.com/termux/termux-app/issues/5185)） | proot 与拦截器都改名 `lib*.so` 放进 `jniLibs/arm64-v8a/`，安装后位于 `nativeLibraryDir`，系统自带可执行权限（NetHunter Rootless 等无 root 发行版同一套路）。rootfs 里派生的 ELF 由 `LD_PRELOAD` 的 termux-exec 通过 `/system/bin/linker64` 加载 |
| **体积**：解压后 1–3 GB | rootfs 以 tar.gz 放 assets；首启解压到 `files/rootfs`；sha256 校验；解压中断不会留下"能启动但残缺"的状态 |
| **后台存活**：息屏/切走后进程被回收 | 前台服务 + dataSync 类型；通知常驻显示状态；App 端不主动杀 |

---

## 4. 风险登记表（这是本文最重要的部分）

| 编号 | 风险 | 失败特征（怎么看） | 处置方向 |
|---|---|---|---|
| **R1** | `nativeLibraryDir` 里的 `libproot.so` 仍无法执行 | `logcat` 出现 `EACCES` / `ENOEXEC` / `Permission denied`（过滤 `DeepTutorEmbedded`） | 确认 `android:extractNativeLibs` 为 true；确认 ABI 是 arm64-v8a；试 `chmod 0755` 后再 exec |
| **R2** | proot 找不到自己的 loader（编译期内置路径不匹配） | `proot: cannot open loader` / `loader for pid ... not found` | 把 loader 作为 asset 解压到 `files/proot/loader` 并设 `PROOT_LOADER`（代码已支持）；或改用 termux 官方 deb 里的 loader |
| **R3** | rootfs 里的 ELF 被 W^X 拦住（拦截器没生效） | `execve ... Permission denied` 且 `LD_PRELOAD` 未出现在进程环境 | 用 `cat /proc/<pid>/environ` 确认 `LD_PRELOAD`；确认 `libtermuxexec.so` 真在 `nativeLibraryDir` |
| **R4** | ptrace 被 SELinux/seccomp 限制 | `proot info: ptrace ... Operation not permitted` | 已设 `PROOT_NO_SECCOMP=1`；仍失败则某些 ROM 无解（需记录机型） |
| **R5** | 手机内存不足 | 进程被杀、`ActivityManager: lowmemorykiller` | 用 `minimal` extras（不带知识库/faiss）；或放弃手机本机方案 |
| **R6** | 前端起来了但后端没起（Node/Python 之一崩） | 3782 能开但页面 502；日志里 Python traceback | 看 `files/logs/embedded.log`（代码已落盘） |

---

## 5. 真机联调步骤

准备：一台 arm64 手机、adb、`dataSync` 前台服务通知权限（Android 13+ 可关，不影响服务运行）。

```bash
# A. 构建（在仓库里，CI 或本机 Ubuntu）
cp deploy/single-apk/github-workflow.yml .github/workflows/build-single-apk.yml   # 或用仓库变量指定预编译 proot
# 产出 dist/DeepTutor-Mobile-v<ver>.apk，体积通常 300–700 MB

# B. 装上并开日志
adb install -r dist/DeepTutor-Mobile-v1.3.4.apk
adb logcat -c && adb logcat -s DeepTutorEmbedded DeepTutorEmbeddedSvc AndroidRuntime

# C. App 里点「初始化运行时」→ 期望日志：开始解压 → 校验和 OK → 解压完成
#    （首次 1–3 分钟，注意存储剩余空间）

# D. 点「启动内置服务」→ 期望：命令打出来、进程存活、最终 "服务已就绪"
#    若失败，按第 4 节的失败特征对号入座

# E. 在 App 里把地址设成 http://127.0.0.1:3782 → 应该直接进 DeepTutor 界面

# F. 换后台/息屏 5 分钟后再回来 → 服务应仍在（通知栏有"DeepTutor 内置服务"）
```

若需要 `run-as` 查看解压结果（`run-as com.deeptutor.mobile ls files/rootfs`），
得让 APK 可调试：在临时 Manifest 里加 `android:debuggable="true"`（`build-apk-linux.sh` 里改一行即可）。

---

## 6. 体积预算（估算，以 CI 实跑为准）

| 组成 | 估算 |
|---|---|
| Debian 基础（bookworm，去文档/缓存） | 250–350 MB |
| python3 + FastAPI/uvicorn/openai 等 | 300–600 MB |
| Node 22 运行时 | ~120 MB |
| deeptutor 各模块 + `deeptutor-web`（预构建前端） | 200–400 MB |
| **解压后合计** | **约 1–1.5 GB**（装 `full` 会更多） |
| assets 里的 tar.gz（gzip） | 约 350–600 MB |

---

## 7. 这一版刻意没做

- 没有 rootfs 增量更新（换版本要重装 APK，重新解压）
- 没有"内置模式与非内置模式的包体区分"开关（CI 变量控制）
- 没有做端口冲突时的自动换端口（固定 3782）
- 没有做解压中断后的续传（中断就重来，靠 sha256 兜底）
- 没有在 Android 13+ 上主动申请通知权限（服务能跑，只是通知不显示）

---

## 8. 验收标准（达到即算方案 B 成功）

1. 单 APK 装机后，**不装 Termux、不连电脑**，点两次按钮即可在手机上打开 DeepTutor；
2. 冷启动到可用 ≤ 15 秒（已解压的前提下）；
3. 息屏 5 分钟后回来服务仍在；
4. `files/rootfs` 解压后与 `assets/rootfs.sha256` 一致；
5. 对话、文件上传、导出下载三个基本动作可用。

---

## 9. 与方案 A 的关系

方案 A（APK + Termux）已经在 v1.0.2 里可用，**不依赖本文任何未验证环节**。
方案 B 走通之前，建议继续用 A 或直接用 NAS。B 的价值只在于"真的只想要一个 APK"。
