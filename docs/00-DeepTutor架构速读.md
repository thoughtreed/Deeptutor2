# 00 DeepTutor 架构速读（源码精读笔记）

读的是 `HKUDS/DeepTutor` v1.7.5（`deeptutor/__version__.py`）的源码树。本文只记录
**与"做一个安卓端"直接相关**的事实，每条都标了出处，便于你复核。

---

## 1. 三层结构

```
┌─ 界面层 ─────────────────────────────────────────────┐
│ web/            Next.js App Router（TypeScript + Tailwind）│
│                 既有桌面三栏，也有以 768/1024 为断点的移动布局 │
└───────────────┬──────────────────────────────────────┘
                │ 同源请求：/api/*  /ws  /files/*（相对路径）
┌───────────────▼──────────────────────────────────────┐
│ 代理层  web/proxy.ts（Next middleware）                │
│   把 /api、/ws、/files 转发到后端（NEXT_PUBLIC_API_BASE）│
└───────────────┬──────────────────────────────────────┘
┌───────────────▼──────────────────────────────────────┐
│ 服务层  deeptutor/   FastAPI + LlamaIndex + 各家 SDK    │
│   deeptutor/api/main.py        路由与 /health 系列      │
│   deeptutor/runtime/launcher.py 启动器（进程编排）       │
│   deeptutor/services/           配置、setup、provider   │
└──────────────────────────────────────────────────────┘
```

启动器 `launcher.py` 同时拉起两个子进程：

- 后端：`uvicorn deeptutor.api.main:app --host 0.0.0.0 --port <backend_port>`
- 前端：Next standalone（或源码模式的 `next dev`/`next start`），`HOSTNAME=0.0.0.0`，`PORT=<frontend_port>`

## 2. 端口与访问路径（决定手机填什么）

| 事实 | 出处 |
|---|---|
| 前端默认 **3782** | `deeptutor/services/setup/init.py` `get_frontend_port`（docstring 写明 default 3782） |
| 后端端口由 init 决定，前端通过 `DEEPTUTOR_API_BASE_URL` 找到它 | `launcher.py` 中 `common_env["DEEPTUTOR_API_BASE_URL"] = backend_url` |
| 只有前端端口需要对外开放 | `web/lib/proxy-policy.ts`：`isBackendPath()` 覆盖 `/api/`、`/ws`、`/files/` |
| 后端与前端都绑 `0.0.0.0` | `deeptutor/api/run_server.py`、`launcher.py`（`HOSTNAME`/`--host`） |
| 健康检查：`/health/live` → `{"status":"alive"}`；`/health/ready` 未就绪返回 503 | `deeptutor/api/main.py` |

**推论**：手机只要一个地址 `http://<电脑IP>:3782`；填后端端口会被 `/` 返回的
`{"message":"Welcome to DeepTutor API"}` 暴露——本 App 的诊断就是靠这个特征把它揪出来的。

## 3. 前端为什么能直接给手机用

- `web/hooks/useDevice.ts`：以 **768 / 1024px** 划分 mobile/tablet/desktop，与 Tailwind 的
  `md`/`lg` 严格对齐；注释明确要求"CSS 负责首屏，JS 只负责有状态的那一半"。
- 大量 `max-md:` / `md:hidden` 类用于侧栏抽屉、阅读器分栏、选区气泡。
- 客户端请求走 `web/shared/api/client.ts` 的 `apiUrl()` → `scopedUrl()`，
  **保持相对路径**（同源才加 `dt_workspace` 查询参数），不会把 `localhost` 写死进 JS。
  这是"手机换个 IP 就能用"的根本原因。
- 明文 http 的兼容：`web/lib/clipboard.ts` 注释专门解释了"启动器打印 localhost，但局域网
  别人拿到的是 `http://<lan-ip>:3782`，那里 `navigator.clipboard` 是 undefined"，
  因此保留 `execCommand` 兜底。

## 4. 桌面版是怎么做的，以及为什么安卓不能照抄

`apps/desktop/` 是一个 Electron 壳（`main.mjs` + `src/platform.mjs`）：

- 打包 **Python 3.12.13 + Node 22.23.4 + Next standalone 产物**（`scripts/build-runtime.mjs`）；
- 首次启动安装自带运行时，在回环地址起两个服务，窗口加载 `http://localhost:<frontend_port>`；
- 用 User-Agent 标记 `OpenDeepTutor/<version> (macOS; arm64)` 让 Web 端识别"我在桌面壳里"；
- 核心包用 Ed25519 签名（`runtime.json` + `.tar.gz`），支持带校验和回滚的运行时升级。

安卓无法照抄的三个硬约束：

1. **没有可嵌入的 CPython**：Android 不走 glibc，PyPI 上大量二进制轮子无 `android-aarch64` 版本；
   Chaquopy 只适合小脚本，撑不起 LlamaIndex + 各家 SDK 这套依赖。
2. **没有可嵌入的 Node**：前端是 Next.js standalone（需要 Node 进程做 SSR/中间件代理），
   `nodejs-mobile` 已停止维护且跑不动这个构建。
3. **算力与体积**：模型推理、向量索引、Manim 渲染都不该发生在手机上。

所以安卓端的正确形态是**瘦客户端**：把已经为窄屏设计好的 Web 界面装进原生壳，
并把浏览器给不了的东西补上（常驻入口、地址记忆、原生错误页、拍照上传、下载落盘、返回键）。

## 5. 其他与本项目相关的观察

- **多用户与鉴权是可选的**（`data/user/settings/auth.json`）。默认单用户无密码——
  这意味着"把 3782 暴露到局域网"等于把模型额度也暴露了，文档里反复强调这点。
- **CLI 是一等公民**：`deeptutor run <capability> "<msg>" --format json` 输出 NDJSON，
  适合被别的 agent 驱动；这与"手机端只做交互"的判断一致。
- **数据都在服务端**：`data/user/<uid>/`（对话、记忆、笔记本、知识库）、`data/system/`（鉴权、授权、
  审计、user-secrets）。所以卸载 App 不丢任何学习数据。
- **模块化安装**（`deeptutor module enable/disable`）：`solve` / `research` / `reading` / `books` ……
  手机上看到哪些入口，取决于服务端启用了哪些模块。
