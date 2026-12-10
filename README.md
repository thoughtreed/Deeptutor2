# DeepTutor 移动端（Android）

把 [DeepTutor](https://github.com/HKUDS/DeepTutor)（HKUDS，v1.7.5，Apache-2.0）装到安卓手机上的**非官方社区 Android 客户端**。

> 本 App 不是 HKUDS 官方发布版。

---

## 1. 两条路，现在都能走

| 方案 | 手机负责 | 需要什么 | 适用 |
|---|---|---|---|
| **A. 纯客户端** | 只做交互（WebView 壳） | 局域网/公网有一台跑着 DeepTutor 的电脑或 NAS | 已有服务器、只想在手机上用 |
| **B. 单 APK 全栈**（推荐，已实测可用） | **全部**：Debian + Python + Node + DeepTutor 都在手机里 | 一台 arm64 手机，310 MB 安装包 | **完全不用电脑、不用 NAS、不用 Termux** |

方案 B 的实现方式：把 arm64 Debian rootfs 和 proot 二进制打进 APK，启动时解压到应用私有目录，
用 proot 在 Android 上跑完整的 Linux 用户态，再由它启动 FastAPI（8001）与 Next.js（3782）。

Android 10+ 的 W^X 限制要求可执行文件位于 `nativeLibraryDir`，因此 proot / loader 以 `lib*.so`
形式随 APK 下发；rootfs 压缩包放在 `assets/`。

---

## 2. 现状（v1.3.4，全部为真机实测）

机型：努比亚 PGP110，Android 15，arm64-v8a，16 GB 内存。

| 能力 | 状态 | 证据 |
|---|---|---|
| 单 APK 内置运行时 | ✅ | proot 退出码 0，`PROOT-OK`；rootfs 链接结构正确 |
| 服务启动（8001 + 3782） | ✅ | 冷启动 1–5 分钟；`3782` 返回 200（`<title>DeepTutor</title>`） |
| 聊天 | ✅ | 阿里 Token Plan `qwen3.7-max`：14 秒 / 3 次工具调用；Kimi `k3.1-pro` 也可用 |
| 语音输入 | ✅ | v1.3.4 修权限；v1.4.2 起模块内置，`POST /api/voice/stt` 返回真实转写 |
| 知识库模块 | ✅ | `knowledge: installed/enabled/ready = True`（App 内一键安装） |
| 建库 + PDF 解析 + 索引 | ✅ | `pageindex-oss`，`version-1`，`doc_count=1`，中文无乱码 |
| 聊天自动调用知识库 | ✅ | 界面「资源→知识库」挂载后，实测答出 PDF 内的 `PGP110` / `8001` |
| 向量检索（LlamaIndex） | ✅ | 硅基流动 `BAAI/bge-m3`（1024d）+ BM25 混合；`vec-kb` 实测引用文档作答 |

---

## 3. 快速开始（方案 B）

1. 安装 **542 MB 的完整包 v1.4.2**（首次必须；之后升级用 411 KB 的瘦包即可）
2. 打开 App → 连接向导下滑 → 「内置运行时」卡片 → **初始化运行时**（解压约 1.2–1.5 GB，1–3 分钟）
3. 点 **启动内置服务**，等状态变绿（首次 1–5 分钟）
4. 地址填 `http://127.0.0.1:3782` → **保存并连接**
5. 在 Settings → Catalog 配置模型（详见 `docs/12`）
6. 知识库/语音：v1.4.2 已内置，无需额外安装；直接把知识库挂到聊天即可

详细步骤见 **[docs/11-手机上使用单APK.md](docs/11-手机上使用单APK.md)**。

---

## 4. 已知限制（别踩）

- **百炼 Token Plan / Kimi 都没有 embedding** → 不配 embedding 时知识库只能用 `pageindex-oss`（无向量、仅 PDF）；
  配一个硅基流动 key（`BAAI/bge-m3`，有免费额度）即可解锁 `llamaindex` 向量检索与任意格式。
- **百炼 Token Plan 必须用专属 Base URL**，否则 401：
  `https://token-plan.cn-beijing.maas.aliyuncs.com/compatible-mode/v1`
- **聊天默认不挂知识库**：新会话的 `knowledge_bases` 为空数组，需要在界面「资源 → 知识库」里勾选（`docs/12` §5 有实测步骤）。
- **应用更新会换 `nativeLibraryDir`**：动态库软链需每次重建（v1.3.2 已修）。
- **卸载或"清除数据"会删掉 rootfs**：必须重装 310 MB 完整包。
- **不能降级安装**：新包 `versionCode` 必须 ≥ 已装版本。
- 高负载发热明显，建议插电使用。

---

## 5. 构建

两条路径：

**① 本地构建（无需 Gradle/Android Studio）**

```powershell
.\build-apk.ps1 -SdkRoot "C:\path\to\android-sdk"
```

产出瘦包（不含 rootfs），约 411 KB，用于日常迭代。

**② CI 构建完整单 APK（含 rootfs）**

`.github/workflows/build-single-apk.yml`：QEMU + `--platform linux/arm64` 里用 debootstrap 造 rootfs、
`pip install deeptutor[...]`，再与本项目代码一起打包签名（固定 keystore，来自 Secret `DEEPTUTOR_KEYSTORE_B64`）。

```powershell
gh workflow run build-single-apk.yml --repo <owner>/<repo> --ref main
gh run download <run-id> -n DeepTutor-Mobile-single-apk -D ./out
```

细节见 `docs/10-单APK构建与调试.md`。

---

## 6. 文档索引

| 文件 | 内容 |
|---|---|
| `docs/00` | DeepTutor 架构速读 |
| `docs/01`–`docs/03` | 服务端准备 / 安装与连接 / 常见问题（方案 A） |
| `docs/04` | 用 Termux 在手机本机跑（方案 B 的轻量替代） |
| `docs/05` | 构建与二次开发 |
| `docs/06`–`docs/08` | NAS / 极空间 Z4 / 外网访问 |
| `docs/09`–`docs/11` | 单 APK 方案评估、构建调试、**手机使用指南** |
| **`docs/12`** | **知识库与模型配置（Token Plan / PageIndex / embedding 限制）** |
| **`docs/13`** | **无线调试与脚本化操作（adb pair / mDNS / 端口转发 / 自动化陷阱）** |
| **`docs/14`** | **真机排障记录（症状 → 根因 → 修复，10 类问题）** |

---

## 7. 版本记录

| 版本 | code | 关键变化 |
|---|---|---|
| v1.1.0 | 4 | 首版单 APK 可构建 |
| v1.1.2 | 6 | 固定签名（可覆盖升级）；真机跑通后端 |
| v1.2.0–v1.2.2 | 12–16 | rootfs 内注入 psutil/worker_identity 补丁（幂等整函数重写） |
| v1.3.0 | 17 | 补丁烙进 CI rootfs；应用内安装 knowledge 模块 |
| v1.3.1 | 18 | 写入可用 DNS；就绪等待 240s→600s |
| v1.3.2 | 19 | 每次构造 guest 进程前重建动态库软链（修 `libtalloc.so.2`） |
| v1.3.3 | 20 | 直接给 psutil 源码打补丁（修 `/proc/stat` 导致的索引失败） |
| v1.3.4 | 21 | WebView 麦克风权限（`onPermissionRequest` + `RECORD_AUDIO`） |
| v1.3.5 | 22 | 尝试开启 WebView 远程调试（CDP） |
| v1.4.0 | 24 | 单 APK 内置 knowledge（541 MB） |
| v1.4.1 | 25 | 修语音 404：安装集合扩到 knowledge,parsing,mastery,notebook,reading |
| **v1.4.2** | **26** | **完整单 APK（542 MB）：8 个模块全内置，装完即有知识库+向量检索+语音** |
| **v1.3.6** | **23** | **修正 CDP 开关时机（须在 setContentView 之前），WebView 可被远程驱动** |

---

## 8. 许可与归属

- DeepTutor 本体：Apache-2.0，版权归 HKUDS
- 本 Android 封装层：随附 `LICENSE` 使用
- Debian rootfs 内各组件遵循其各自许可证
