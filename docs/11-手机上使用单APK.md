# 11 在你的安卓手机上使用单 APK（内置运行时）

适用版本：

| 包 | 大小 | 用途 |
|---|---|---|
| `DeepTutor-Mobile-SINGLE-APK-v1.4.2.apk` | **542 MB** | **推荐：一步到位**。内置 `server/providers/web/knowledge/parsing/mastery/notebook/reading`，装完即有知识库 + 向量检索 + 语音，**不需要再点安装扩展模块** |
| `DeepTutor-Mobile-THIN-v1.4.1.apk` | 411 KB | 日常升级（不含 rootfs，复用已解压的运行时） |

**不需要 NAS、不需要电脑常开、不需要 Termux。**

---

## 1. 装

1. 把 APK 传到手机（USB 拷到 `Download`，或用微信/网盘发给自己）。
2. 用文件管理器点开它。
3. 首次会提示"安装未知来源应用"：允许你正在用的这个文件管理器/微信安装即可
   （Android 14/15 路径：设置 → 应用 → 特殊应用权限 → 安装未知应用 → 选中那个来源 → 允许）。
4. 装的时候可能会转一会儿——310 MB，正常。

> 若系统提示"Play 保护机制已阻止"：选 **仍要安装**。原因是签名是自签名证书、且不在商店分发。

## 2. 初始化（只做一次）

打开 App → 连接向导往下滑 → **「内置运行时（实验性）」** 卡片 → 点 **初始化运行时**。

- 这一步把 APK 里的 310 MB rootfs 解压到应用私有目录（约 1.2–1.5 GB）
- 预计 **1–3 分钟**，期间别切走、别锁屏
- 状态行会走百分比；结束后显示"解压完成"
- 解压后会做一次 sha256 校验，不一致会直接报错并删掉半成品（不会留下坏运行时）

## 3. 启动

点 **启动内置服务**。

- 会起一个前台服务，通知栏出现「DeepTutor 内置服务」
- App 会等 `127.0.0.1:3782` 就绪，**首次 1–5 分钟**（Python + Next.js 都要起）
- 状态变绿并显示"服务已就绪"

> **关于"等待就绪超时"**：从 v1.3.1 起等待上限是 **600 秒**。若仍超时但进程还活着，
> 服务很可能只是起得慢——直接点 **保存并连接** 通常就能进（实测 3782 有时比日志提示晚 1–2 分钟才通）。

然后在连接向导里填地址：

```
http://127.0.0.1:3782
```

点 **保存并连接** → 进入 DeepTutor 界面。

> 这是 `localhost` 唯一合法的场景——服务就在手机上。

### 3.1 安装知识库/语音模块（仅 v1.4.2 之前的包需要）

> **v1.4.2 起不需要这一步**：`knowledge`、`parsing`、`mastery`、`notebook`、`reading` 已全部打进 rootfs。
> 只有用旧包（v1.4.0 及更早）或瘦包时，才需要点下面这个按钮补齐。

点 **「安装扩展模块：知识库 + 语音（联网，约 600 MB–1 GB）」** →

```
=== module list (before) ===
=== pip install deeptutor[knowledge] ===
=== enabling modules ===
=== module list (after) ===        ← knowledge 应显示 installed/enabled/ready
=== done ===
```

- 会自动先停掉内置服务（避免边跑边改 venv），装完提示"请重新启动内置服务"
- v1.3.1 起会自动写入可用 DNS（`223.5.5.5 / 119.29.29.29 / 8.8.8.8`），否则 pip 会因解析失败卡住
- 装完必须 **再点一次「启动内置服务」** 才会生效

验证是否成功（电脑侧通过 `adb forward` 后）：

```bash
curl -s http://127.0.0.1:18001/api/modules | findstr knowledge
# knowledge  installed=True enabled=True ready=True
```

模块的详细配置（模型、embedding、PageIndex）见 **`docs/12-知识库与模型配置.md`**。

### 3.2 语音输入

v1.3.4 起支持。点聊天输入框旁的麦克风 → 系统会弹「允许"DeepTutor"使用麦克风?」→ 允许即可。
（v1.3.3 及更早会直接报 `Microphone permission denied.`，原因是 WebView 壳缺 `onPermissionRequest`。）

### 3.3 把知识库挂到聊天（建好库之后）

建好库不等于聊天会用。需要在聊天页把库挂到当前会话：

1. 聊天页底部输入框左侧点 **`资源`**
2. 面板里点 **`知识库`**（后面显示「默认」）
3. 选中目标库（如 `kimi-kb2`）→ 关闭面板
4. 输入框左侧数据库图标出现**橙色小点** = 已挂载

实测效果：问「测试设备型号和后端端口」，回答会引用 `dt-report.pdf` 并给出 `PGP110` / `8001`。

完整步骤与 API 交叉验证见 **`docs/12` 第 5 节**；用 CDP 脚本自动完成这几步见 **`docs/13` 第 8 节**。


## 4. 让它别被系统杀掉（nubia / Obric UI 尤其重要）

1. 系统设置 → 应用 → DeepTutor → 电池 → **不优化 / 允许后台活动**
2. 任务管理器里给 DeepTutor **加锁**（防止一键清理把它清掉）
3. 若系统有"自启动管理"，把 DeepTutor 打开

不做的后果：息屏几分钟后服务被杀，App 回到前台会看到连接失败的错误页（数据不丢，重启服务即可）。

## 5. 首次配置模型（必做，否则问不出东西）

服务起来后，在 App 里进 **设置（Settings）→ Catalog / Providers**，或者在电脑上通过
`adb forward tcp:18001 tcp:8001` 后用 API 写入（写法见 `docs/12` 第 3 节）。

两条实测可用的线路：

| 服务 | 关键点 |
|---|---|
| **阿里云百炼 Token Plan 个人版** | Key 是 `sk-sp-` 开头；**必须**配专属 Base URL `https://token-plan.cn-beijing.maas.aliyuncs.com/compatible-mode/v1`，用通用 `dashscope` 地址会 401 |
| **Kimi / Moonshot** | Base URL `https://api.moonshot.cn/v1`，binding 用内置的 `moonshot` |

验证连接成功（电脑侧）：

```bash
curl -s -X POST -H "Content-Type: application/json" -d "{}" http://127.0.0.1:18001/api/system/test/llm
# {"success":true,"message":"LLM connection successful","model":"qwen3.7-max",...}
```

> ⚠️ **重要限制**：百炼 Token Plan 与 Kimi **都没有 embedding 模型**。
> 因此知识库只能用 `pageindex-oss` 引擎（无向量、只吃 PDF），向量检索（`llamaindex`）需要额外配一个
> 带 embedding 的服务（如硅基流动）。详见 `docs/12`。


## 6. 出问题怎么查

**先看 App 自带的日志**：连接向导 →「**查看启动日志**」→ 里面是内置服务的完整输出（后端 stderr 都在），
可点「复制」。绝大多数问题在这一屏就能定位。

要更深入地查，用无线调试连电脑（不需要数据线，做法见 `docs/13`）：

```powershell
adb pair  <IP>:<配对端口> <配对码>      # 首次
adb connect <IP>:<连接端口>
adb forward tcp:13782 tcp:3782
adb forward tcp:18001 tcp:8001
```

再对照 **`docs/14-真机排障记录.md`** 的症状表：

| 日志特征 | 含义 | 详见 |
|---|---|---|
| `EACCES` / `ENOEXEC` / `Permission denied` | `libproot.so` 没拿到可执行权限 | docs/14 §1 |
| `cannot open loader` / `loader for pid` | proot 找不到 loader | docs/10 风险表 |
| `ptrace ... Operation not permitted` | ROM 拦了 ptrace | docs/10 风险表 |
| `libtalloc.so.2 not found` | 动态库软链失效（多见于覆盖升级后） | docs/14 §1 |
| `Failed to resolve 'pypi.org'` | guest 内没有可用 DNS | docs/14 §2 |
| `psutil.AccessDenied` / `/proc/stat PermissionError` | Android 的 /proc 限制 | docs/14 §4、§5 |
| 进程活着但 3782 连不上 | Python 或 Node 崩了 / 起得慢 | docs/14 §3 |

App 内的日志文件路径：`/data/data/com.deeptutor.mobile/files/logs/embedded.log`


## 7. 重置与卸载

- **想重新解压**：系统设置 → 应用 → DeepTutor → 存储 → **清除数据**（会同时清掉记住的地址）
- **卸载**：正常卸载即可。卸载会删掉解压出来的 rootfs，**不会**影响任何云端数据
- **换新版本**：直接装新 APK 覆盖（同一签名）；若提示签名不一致，先卸载再装（会丢本地解压内容，重装后可重新初始化）

## 8. 代价（说实话）

- **发热耗电**：持续对话时明显发热，建议插电；6000 mAh 电池能撑，但不是"轻量应用"
- **首启慢**：每次冷启动服务要 1–3 分钟（Python + Next.js 都要初始化）
- **功能缺口**：Manim 动画、视频渲染这类要系统工具的能力用不了；知识库解析比电脑慢
- **比 NAS 卡**：proot 有 syscall 转发开销，但你的 8 Elite + 16 GB 是这个方案能做的最好硬件了
