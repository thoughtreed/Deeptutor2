# 04 把 DeepTutor 直接跑在手机上（不需要电脑/NAS）

## 1. 先判断值不值

| | 手机本机（本文） | NAS / 电脑 |
|---|---|---|
| 手机能用 | ✅ | ✅ |
| 需要另一台设备常开 | ❌ | ✅ |
| 性能 | 手机 CPU，发热耗电 | 好得多 |
| 首次部署耗时 | 30–90 分钟（看网络） | 5–15 分钟（拉镜像） |
| 失败风险 | 中（原生依赖） | 低 |
| 占用空间 | 3–5 GB | NAS 15 GB |

**结论**：能做，官方包结构也支持。但如果没有"完全不要第二台设备"的硬需求，
NAS/电脑仍是更省心的选择。本文给你的是能真正跑起来的那条路。

---

## 2. 为什么这条路可行（三个关键事实）

**① 前端是预构建的，手机上不需要编译 Next.js**

PyPI 把 Next.js 的 standalone 产物打进了 `deeptutor-web` 这个包（`pyproject.toml` 的
`deeptutor_web = ["**/*", ".next/**/*"]`，`MANIFEST.in` 也 `recursive-include deeptutor_web/.next`），
启动时 `_packaged_web_dir()` 找到 `server.js`，直接 `node server.js` 跑起来：

```python
# deeptutor/runtime/launcher.py
packaged = _packaged_web_dir()
if packaged is not None:
    if not node: raise SystemExit("Node.js 20+ is required ...")
    return FrontendRuntime("packaged", [node, str(runtime_web / "server.js")], runtime_web)
```

也就是说：**手机只需要一个 Node 运行时**，不需要 `npm install`、不需要 `next build`
（那一步才是真正会榨干手机内存的）。仅当你用源码检出（`git clone`）时才需要构建。

**② 模块可以分级安装，先避开最重的依赖**

`deeptutor[full]` 会连带装上 `deeptutor-knowledge`（`faiss-cpu`、`llama-index`、`numpy`）、
`deeptutor-parsing`（`PyMuPDF`）等。这些是手机上的主要风险点。
但"Web 界面 + 聊天"其实只需要三件：

```
deeptutor[server,providers,web]
```

先用这个跑通，再按需加模块（`deeptutor module install knowledge`），失败面小得多。

**③ 用 proot 里的 Debian，而不是 Termux 原生 pip**

| | Termux 原生 | proot Debian |
|---|---|---|
| pip 平台标签 | `android_aarch64` | `manylinux_aarch64` |
| PyPI 轮子命中率 | 很低，多数要现编译 | 高，numpy/Pillow/cryptography 等直接下轮子 |

PyMuPDF、faiss、cryptography 在 Termux 原生环境里基本都要拉 NDK 编译，成功率极低；
在 proot 的 Debian 里它们大多是现成轮子。**这是本文选择 proot 的唯一理由。**

---

## 3. 前置条件

| 项 | 要求 |
|---|---|
| CPU | **arm64**（`uname -m` 输出 `aarch64`）。32 位 ARM 不支持 |
| 内存 | 建议 **8 GB 以上**；6 GB 能跑但吃紧 |
| 空间 | **≥ 5 GB**（含 Debian 根文件系统、venv、Node） |
| Termux | 从 **F-Droid / GitHub Releases** 装，**不要用 Play 商店版**（已停更） |
| 网络 | 能访问 pypi.org 与 nodejs.org（国内建议先配 pip 镜像） |

---

## 4. 一键脚本（推荐）

交付物里带了一个脚本：[`deploy/termux/setup-deeptutor.sh`](../deploy/termux/setup-deeptutor.sh)。

```bash
# 1) 把脚本传到手机，在 Termux 里执行
bash setup-deeptutor.sh minimal     # Web 界面 + 聊天（推荐先跑这个）
# 安装完成后：
bash setup-deeptutor.sh init        # 交互式：选端口 + 配模型 provider
bash setup-deeptutor.sh start       # 前台启动；Ctrl+C 停止
bash setup-deeptutor.sh status      # 检查 3782 是否可访问

# 想要全套模块（含知识库/向量检索）时再执行：
bash setup-deeptutor.sh full
```

脚本做了什么：

1. 装 `proot-distro`，创建 Debian 根文件系统；
2. 在 Debian 里 `apt` 装 python3 / venv / 编译工具 / 证书；
3. 从 nodejs.org 拉 **linux-arm64** 的 Node 22 解到 `/opt/node`；
4. 建 venv `/opt/dt`，`pip install -U "deeptutor[server,providers,web]"`；
5. 建 `deeptutor` 命令软链；
6. 提示下一步（init / start / App 地址）。

> 脚本是 bash，已用 `bash -n` 做过语法检查；但**没有在真实 Android 设备上跑过**
> （本次交付环境没有手机）。第一次跑请留在前台看输出，遇到错误按第 9 节处理。

---

## 5. 手动步骤（不想用脚本时）

```bash
# Termux 里
pkg update && pkg install -y proot-distro
proot-distro install debian
proot-distro login debian
```

进入 Debian 后：

```bash
apt-get update
apt-get install -y --no-install-recommends python3 python3-venv python3-dev \
  build-essential pkg-config libssl-dev libffi-dev zlib1g-dev curl ca-certificates xz-utils git

# Node 22 arm64（先确认文件名）
curl -fsSL https://nodejs.org/dist/latest-v22.x/ | grep -oE 'node-v22[0-9.]+-linux-arm64\.tar\.xz' | head -1
curl -fsSLo /tmp/node.tar.xz https://nodejs.org/dist/latest-v22.x/node-v22.23.5-linux-arm64.tar.xz
tar -xJf /tmp/node.tar.xz -C /opt && mv /opt/node-v22.23.5-linux-arm64 /opt/node
ln -sf /opt/node/bin/node /usr/local/bin/node
ln -sf /opt/node/bin/npm  /usr/local/bin/npm
node -v

python3 -m venv /opt/dt
/opt/dt/bin/pip install -U pip wheel
/opt/dt/bin/pip install -U "deeptutor[server,providers,web]"
ln -sf /opt/dt/bin/deeptutor /usr/local/bin/deeptutor
```

然后：

```bash
deeptutor init            # 交互式：端口 + provider
deeptutor start --no-browser
```

---

## 6. 常驻与省电

```bash
termux-wake-lock                  # 防止深度休眠杀掉进程
# 系统设置 → 应用 → Termux → 电池 → 不优化 / 允许后台活动
```

想让它脱离终端：

```bash
proot-distro login debian -- bash -lc 'deeptutor start --no-browser --detach'
```

停止：`deeptutor stop`（配合 `--detach` 使用）。

---

## 7. App 怎么连

在 App 连接向导里填：

```
http://127.0.0.1:3782
```

这是唯一一个 `localhost` 合法的场景——服务就在手机上，Termux 与 App 共享同一个网络命名空间。

> App **v1.0.1 起**：只有在"连不上"时才会出现"localhost 指手机自己"的提示，
> 服务正常运行时不会再误警告。

---

## 8. 资源与代价（说实话的部分）

- **内存**：Debian + Python（FastAPI + 各 SDK）+ Node（Next.js server）同时在跑，
  峰值可观。手机上再开会话密集型应用，OOM 概率上升。
- **发热与耗电**：持续流式对话时手机明显发热，建议插电使用。
- **后台回收**：国产 ROM 会杀后台。除电池优化外，部分机型还需"允许自启动 / 锁定后台"。
- **能力缺失**：`math-animator`（Manim/LaTeX）、视频渲染这类需要系统工具的功能，
  在手机上基本不可用；知识库解析慢，别指望索引几百个 PDF。
- **端到端延迟**：proot 有 syscall 转发开销，加上手机 CPU，会比 NAS 卡一些。

---

## 9. 失败处置

| 现象 | 原因 | 处置 |
|---|---|---|
| `pip install` 卡在编译 `faiss-cpu` / `PyMuPDF` | 缺编译工具，或该版本无 aarch64 轮子 | 先只用 `minimal`（不含 faiss）；需要知识库时再 `deeptutor module install knowledge` 单独试 |
| `pip` 下载超时 | 网络 | 用国内镜像：`/opt/dt/bin/pip install -i https://pypi.tuna.tsinghua.edu.cn/simple ...` |
| Node 包名解析为空 | 网络不通或 nodejs.org 被拦 | 手动指定版本号下载 |
| 安装后 `deeptutor: command not found` | 软链没建 | `ln -sf /opt/dt/bin/deeptutor /usr/local/bin/deeptutor` |
| `start` 时报 Node.js 20+ required | Node 没进 PATH | `ln -sf /opt/node/bin/node /usr/local/bin/node` 后重试 |
| 启动后页面打不开 | 端口不是 3782，或后端起不来 | `deeptutor config show` 看端口；看终端里的 traceback |
| 进程过一会儿消失 | 系统杀了 Termux | `termux-wake-lock` + 关电池优化 |
| 手机重启后失效 | 进程已死 | 重新 `bash setup-deeptutor.sh start` |

---

## 10. 验证边界

- **已核对（源码/官方）**：前端以预构建 `server.js` 随包分发（`_packaged_web_dir` + `pyproject` 的
  package-data + `MANIFEST.in`）；按需安装的 extras 名称（`server` / `providers` / `web` / `full`）；
  依赖里哪些是原生包（`faiss-cpu`、`PyMuPDF`、`cryptography`、`tiktoken`）；
  Node 22 的 `linux-arm64` 包名存在（拉取了 nodejs.org 目录清单）。
- **未验证**：整条链路没有在真实 Android 设备上跑过。脚本体量小、步骤线性，但
  proot 下的 pip 轮子命中率、手机内存是否够、ROM 是否杀后台，只能装一次才知道。
  如果卡在某一步，把终端输出发我，我按报错改脚本。
