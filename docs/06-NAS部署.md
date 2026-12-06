# 06 部署到 NAS 的 Docker

> 用**极空间 Z4** 的话直接看 [`07-极空间Z4部署.md`](07-极空间Z4部署.md)：ZOS 的路径写法与
> Compose 支持范围都和群晖不同，那份是专门为它改的。

## 1. 结论：可以，而且这是最合适的落点

DeepTutor 官方镜像适配 NAS 的四个条件，我逐条核对过：

| 核对项 | 结论 | 依据 |
|---|---|---|
| 架构支持 | **amd64 与 arm64 都有** | 查 GHCR 清单：`latest` 与 `1.7.5` 均为 OCI index，含 `linux/amd64`、`linux/arm64` |
| 端口 | 容器 `EXPOSE 8001 3782` | 上游 `Dockerfile`；只需要发布 **3782** |
| NAS 权限模型 | **原生支持 PUID/PGID** | `Dockerfile` 入口脚本按 PUID/PGID remap 非 root 用户 |
| 数据持久化 | 单卷 `/app/data` 覆盖全部状态 | `docker-compose.ghcr.yml` 与 `CONTAINERIZATION.md` |

对手机端来说，NAS 比 PC 更合适：**7×24 在线、内网 IP 固定、自带备份体系**，手机带出门也能通过 Tailscale / DDNS 连回来。

**已知不支持**：32 位 ARM（`armv7l`，少数老入门机型）。判定方法：

```bash
uname -m      # x86_64 或 aarch64 才行；armv7l 不行
```

---

## 2. 先决条件

| 项 | 建议 | 说明 |
|---|---|---|
| 系统 | Synology DSM 7.2+（Container Manager） / QNAP Container Station / 任何 Linux + Docker 24+ | DSM 6 的旧 Docker 套件也能跑，但 compose 支持更弱 |
| 内存 | **可用 ≥ 4 GB** | 镜像内是 Python + Node 双运行时；官方未公布最低内存，此为按组件量的估计，未实测 |
| 磁盘 | 预留 **≥ 15 GB** | 镜像层实测合计：amd64 982 MB / arm64 957 MB（下载体积），解压后更大，再加索引与知识库 |
| 端口 | 3782 空闲 | DSM 占用 5000/5001，通常不冲突 |
| 数据盘 | **NAS 本地卷**（btrfs / ext4） | 不要放 SMB/NFS 共享：容器内有 SQLite 与向量索引，网络文件系统锁语义不可靠 |

---

## 3. 部署

交付物里的 [`deploy/nas/docker-compose.yml`](../deploy/nas/docker-compose.yml) 就是为 NAS 改好的版本，相对上游官方 compose 改了四处（文件头有说明）：

1. **只发布 3782**；8001（后端 API）只绑 `127.0.0.1`。上游 `docs-for-dev/CONTAINERIZATION.md` 明确要求
   "后端 API 只给前端代理访问"，因为后端自身不做鉴权，直连 8001 可绕过登录。
2. **PUID/PGID** 指向 appdata 属主（镜像把进程降权到非 root，`PUID=0` 会被入口脚本拒绝）。
3. **`./appdata:/app/data`** 单卷持久化（含 `data/system` 的鉴权密钥与 OAuth token）。
4. **固定 `1.7.5`** 而非 `:latest`，便于回滚。

### 3.1 Synology Container Manager（图形化）

1. File Station 里建目录：`/volume1/docker/deeptutor/appdata`、`/volume1/docker/deeptutor/workspace`。
2. SSH 查属主（后面要填进 compose）：

   ```bash
   id 你的用户名          # 输出形如 uid=1026 gid=100
   ```

3. Container Manager → **项目** → **新增** → 选择「创建 docker-compose.yml」→
   路径选 `/volume1/docker/deeptutor`，把 compose 内容粘贴进去，把 `PUID/PGID` 改成上一步的值 → 完成。

### 3.2 SSH / 任意 Linux

```bash
mkdir -p /volume1/docker/deeptutor/{appdata,workspace}
cd /volume1/docker/deeptutor
# 放入 docker-compose.yml（改好 PUID/PGID）
docker compose up -d
docker compose logs -f deeptutor
```

### 3.3 单条 docker run（等价写法）

```bash
docker run -d --name deeptutor --restart unless-stopped \
  -p 3782:3782 -p 127.0.0.1:8001:8001 \
  -e PUID=1026 -e PGID=100 -e TZ=Asia/Shanghai \
  -v /volume1/docker/deeptutor/appdata:/app/data \
  -v /volume1/docker/deeptutor/workspace:/workspace \
  -e DEEPTUTOR_WORKSPACE_ROOT=/workspace \
  -e DEEPTUTOR_WORKSPACE_ALLOWED_ROOTS=/workspace \
  ghcr.io/hkuds/deeptutor:1.7.5
```

---

## 4. 最容易踩的坑：PUID / PGID

**症状**（任选其一）：

- 日志出现 `The app will run as uid=… gid=…; the volume must already be writable by that user.`
- 容器反复重启，或启动后立刻退出
- 容器运行但写不进 `appdata`，知识库/设置保存失败
- 报 `Permission denied: '/app/data/...'`

**原因**：镜像把 backend/frontend 降权到非 root 用户（镜像内默认 UID 1000），
入口脚本再把这个用户 remap 成 `PUID/PGID`。如果 `appdata` 目录属于 NAS 上的另一个用户
（群晖常见 `uid=1026`，Unraid 常见 `99:100`），进程就写不进去。

**修法**（二选一，推荐第一种）：

```bash
# A. 让 compose 里的 PUID/PGID 等于目录属主
stat -c '%u:%g' /volume1/docker/deeptutor/appdata

# B. 或把目录交给容器运行用户
sudo chown -R 1000:1000 /volume1/docker/deeptutor/appdata
```

⚠️ **不要**用 `PUID=0` 绕过去——入口脚本会直接拒绝启动，这是有意的安全设计。

---

## 5. 首次启动后必须做的三件事

1. **等健康检查通过**（首次 1–3 分钟）：`docker compose ps` 里 status 变为 `healthy`。
2. **在电脑浏览器打开 `http://NAS_IP:3782`**，进 **Settings → Providers / Language models** 配好模型。
   不配模型，手机端进去也是空的。
3. **开启鉴权**（决定这块算力谁能用）：
   编辑 `appdata/user/settings/auth.json`，把 `enabled` 设为 `true` 并设置管理员账号，然后：

   ```bash
   docker compose restart deeptutor
   ```

   之后在 `/register` 注册首个管理员，再到 `/admin/users` 给家人建普通账号。

> 容器里的**端口、鉴权、模型目录都以 `data/user/settings/*.json` 为准**：入口脚本每次启动
> 都会从 JSON 重新导出环境变量，覆盖 `BACKEND_PORT` / `AUTH_ENABLED` 这类 compose 环境变量。
> 所以改配置的正确姿势是**改 JSON + 重启**，不是改 compose。

---

## 6. 手机连接

在 App 的连接向导里填：

```
http://NAS_IP:3782          # 例：http://192.168.1.20:3782
```

- **不要填 8001**（那是后端 API 端口，App 会提示"这是后端 API 端口"）。
- NAS 用自签 HTTPS 时，勾选「信任自签名 HTTPS 证书」。
- 出门在外：装 Tailscale/ZeroTier 后用其分配的地址；或做 DDNS + 反代（见下节）。

---

## 7. HTTPS（群晖反向代理，推荐）

明文 http 局域网能用，但属于**不安全上下文**：语音输入（`getUserMedia`）、
异步剪贴板 API 等会不可用（详见 `docs/03` 第 4 节）。要这些能力就上 HTTPS。

**步骤（DSM 7）**：

1. 控制面板 → 安全性 → 证书 → 新增 → **从 Let's Encrypt 获取证书**（需要一个解析到该 NAS 的域名）。
2. 控制面板 → 登录门户 → 高级 → **反向代理** → 新增：
   - 来源：`HTTPS`，主机名 `dt.example.com`，端口 `443`
   - 目的地：`HTTP`，主机名 `localhost`，端口 `3782`
3. 同一对话框 → **自定义标题** → 新增 → 选择预设 **WebSocket**（自动补 `Upgrade` / `Connection`）。
   DeepTutor 的流式输出与实时通道依赖它。
4. 手机端地址改为 `https://dt.example.com`。

**如果流式输出"一次性蹦出全文"**：说明反代在缓冲 SSE。DSM 的反代模板不便关缓冲，
此时可在 NAS 上再跑一个 Caddy 作前置（`reverse_proxy localhost:3782 { flush_interval -1 }`），
或直接用 Cloudflare Tunnel（注意其自身也可能缓冲）。

QNAP / 其他 NAS：用 Container Station 里的 Nginx/Apache 反代，要点同上：透传 `Host`、
`Upgrade`/`Connection`、关闭 `proxy_buffering`、放大 `client_max_body_size`。

---

## 8. 备份、升级、回滚

| 操作 | 做法 |
|---|---|
| 备份 | 备份整个 `appdata` 目录（**必须**，含 `data/system` 的鉴权密钥、账号、OAuth token）+ `workspace`。用 Hyper Backup / 快照复制定时做 |
| 升级 | 改 `image:` 的 tag → `docker compose pull && docker compose up -d` |
| 回滚 | 把 tag 改回旧版本 → `up -d`。数据卷不动，通常可直接回退；跨大版本建议先备份并读发行说明 |
| 迁移 | 停容器 → 拷 `appdata` → 新机同路径启动，注意 PUID/PGID 与属主 |

---

## 9. 性能与休眠（NAS 特有问题）

- **ARM NAS 的 CPU 很弱**：文档解析、嵌入、索引会明显慢于 PC。建议把 embedding 配成**云端 API**，
  而不是在 NAS 上跑本地模型（本地模型在 NAS 上基本不现实）。
- **关掉硬盘休眠**：否则每次首次访问要等硬盘唤醒，容易撞上 App 的 6 秒连接超时。
- **别把容器内存限制卡太死**：Python + Node 双运行时，建议给容器 ≥ 2 GB；
  NAS 总内存 2 GB 的机型不推荐（官方无最低内存声明，此为按组件量的判断）。
- 需要数学动画（Manim）、视频处理等能力时，用 `DEEPTUTOR_EXTRAS` / `DEEPTUTOR_APT_PACKAGES`
  在 compose 里声明，**不要** `docker exec` 里现装——重启动就没了。

---

## 10. 排错表

| 症状 | 原因 | 处置 |
|---|---|---|
| 容器 `unhealthy` | 首次初始化还没完成 / 后端起不来 | `start_period` 已给 180s，先等；仍失败看 `logs` |
| 浏览器打开 3782 空白或 502 | 前端起来了但后端没起来 | `docker compose logs deeptutor`，重点看 Python traceback |
| 一直 503 | `/health/ready` 未就绪 | 后端仍在初始化或配置损坏；看日志 |
| 手机连不上，PC 浏览器能开 | 防火墙 / AP 隔离 / 填了 8001 | 见 `docs/03` 第 1 节；确认填的是 3782 |
| `Permission denied` / 反复重启 | PUID/PGID 与目录属主不符 | 见本文第 4 节 |
| `exec format error` | 架构不符（armv7 或拉错架构） | `uname -m` 确认；arm64 机型重 `docker pull` |
| 端口被占用 | 3782 已被别的容器/套件用 | 改 compose 映射**且**同步改 `system.json` 的 `frontend_port` |
| 知识库索引随机损坏 | 数据放在了 SMB/NFS | 迁到本地卷重建索引 |
| 流式输出卡顿/整段蹦出 | 反代缓冲 SSE | 见第 7 节末 |

---

## 11. 和手机 App 的关系

**App 不需要任何改动**：它只是一个普通 Web 客户端，NAS 相比 PC 只是换了个更稳的地址来源。
唯一要记住的是：**NAS 关机/重启期间手机连不上**，App 会显示原生错误页（重试或改地址），
不会丢数据——所有会话都在 NAS 的 `appdata` 里。
