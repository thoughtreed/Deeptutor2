#!/data/data/com.termux/files/usr/bin/bash
# =============================================================================
# DeepTutor 手机本机部署（Termux + proot Debian）
#
# 为什么用 proot Debian 而不是 Termux 原生 Python：
#   Termux 的 pip 平台标签是 android-aarch64，PyPI 上绝大多数二进制包没有对应的轮子，
#   只能现编译（PyMuPDF / faiss / cryptography 全都要）。proot 里的 Debian 用的是
#   manylinux_aarch64 标签，pip 可以直接下预编译轮子。
#
# 为什么只需要 Node、不需要 npm build：
#   DeepTutor 把 Next.js 的 standalone 产物打进了 `deeptutor-web` 包（含 server.js），
#   launcher 用 `node server.js` 直接跑（见 deeptutor/runtime/launcher.py 的
#   _packaged_web_dir），所以手机上不需要编译前端。
#
# 用法（在 Termux 里执行）：
#   bash setup-deeptutor.sh minimal   # 推荐先跑这个：Web 界面 + 聊天（最省依赖）
#   bash setup-deeptutor.sh full      # 全套模块（含知识库/向量检索，失败概率更高）
#   bash setup-deeptutor.sh init      # 初始化配置（交互式，配端口与 provider）
#   bash setup-deeptutor.sh start     # 前台启动后端 + 前端
#   bash setup-deeptutor.sh status    # 看看 3782 通不通
#
# 前置：
#   * Termux 从 F-Droid 或 GitHub Releases 安装（Play 商店版已停更）
#   * 手机为 arm64（uname -m 输出 aarch64）
#   * 预留 5 GB 以上空间，建议 8 GB 可用内存
#   * 已执行 termux-setup-storage 并非必需
# =============================================================================
set -euo pipefail

DISTRO="debian"
ROOTFS="${PREFIX:-/data/data/com.termux/files/usr}/var/lib/proot-distro/installed-rootfs/${DISTRO}"
MODE="${1:-minimal}"

log()  { printf '\033[36m==>\033[0m %s\n' "$*"; }
warn() { printf '\033[33m注意:\033[0m %s\n' "$*"; }
die()  { printf '\033[31m错误:\033[0m %s\n' "$*" >&2; exit 1; }

# ------------------------------------------------------------------ 环境自检
command -v pkg >/dev/null 2>&1 || die "请在 Termux 里运行本脚本。"
ARCH="$(uname -m)"
[ "$ARCH" = "aarch64" ] || die "本脚本只支持 arm64（当前 $ARCH）。32 位 ARM 请改用 NAS/PC 部署。"

case "$MODE" in
  minimal|full|init|start|status) ;;
  *) die "未知模式：$MODE（可选 minimal / full / init / start / status）" ;;
esac

# ------------------------------------------------------- 仅需容器时快速通道
if [ "$MODE" = "status" ]; then
  log "探测 http://127.0.0.1:3782"
  if curl -fsS --max-time 6 -o /dev/null http://127.0.0.1:3782/ 2>/dev/null; then
    echo "前端可访问（HTTP 2xx/3xx）：服务正在运行"
  else
    echo "连不上：服务未启动，或尚未部署。"
  fi
  exit 0
fi

if [ "$MODE" = "start" ] || [ "$MODE" = "init" ]; then
  [ -x "${ROOTFS}/opt/dt/bin/deeptutor" ] || die "尚未安装。先执行：bash setup-deeptutor.sh minimal"
  termux-wake-lock 2>/dev/null || warn "termux-wake-lock 不可用，长时间运行可能被系统杀掉"
  if [ "$MODE" = "init" ]; then
    log "进入容器执行 deeptutor init（交互式）"
    exec proot-distro login "$DISTRO" -- bash -lc 'deeptutor init'
  else
    log "启动 DeepTutor（Ctrl+C 停止；建议先 init）"
    exec proot-distro login "$DISTRO" -- bash -lc 'deeptutor start --no-browser'
  fi
fi

# --------------------------------------------------------------- 安装 proot
log "检查 proot-distro"
if ! command -v proot-distro >/dev/null 2>&1; then
  pkg update -y >/dev/null 2>&1 || true
  pkg install -y proot-distro
fi
command -v proot-distro >/dev/null 2>&1 || die "proot-distro 安装失败。"

if [ ! -d "$ROOTFS" ]; then
  log "安装 ${DISTRO} 根文件系统（约 300 MB，视网络可能较久）"
  proot-distro install "$DISTRO"
else
  log "已存在 ${DISTRO} 根文件系统，复用"
  mkdir -p "${ROOTFS}/opt"
fi

# 剩余空间提示
AVAIL_KB="$(df -Pk "$HOME" | awk 'NR==2{print $4}')"
if [ -n "${AVAIL_KB:-}" ] && [ "$AVAIL_KB" -lt 5242880 ]; then
  warn "可用空间不足 5 GB，pip 安装可能失败。"
fi

# ------------------------------------------------- 写入容器内的安装脚本
INNER="${ROOTFS}/opt/dt-provision.sh"
mkdir -p "${ROOTFS}/opt"
cat > "$INNER" <<'INNER_SCRIPT'
#!/usr/bin/env bash
# 在 proot Debian 内部执行
set -euo pipefail
MODE="${1:-minimal}"
export DEBIAN_FRONTEND=noninteractive
log(){ printf '\033[36m-->\033[0m %s\n' "$*"; }

log "apt 安装基础依赖（python3 / 编译工具 / 证书）"
apt-get update -qq
apt-get install -y --no-install-recommends \
  python3 python3-venv python3-dev \
  build-essential pkg-config \
  libssl-dev libffi-dev zlib1g-dev \
  curl ca-certificates xz-utils git

# ---------------------------------------------------------------- Node 22
if [ ! -x /opt/node/bin/node ]; then
  log "安装 Node 22（linux-arm64）"
  NODE_FILE="$(curl -fsSL https://nodejs.org/dist/latest-v22.x/ \
    | grep -oE 'node-v22[0-9.]+-linux-arm64\.tar\.xz' | head -1 || true)"
  [ -n "$NODE_FILE" ] || { echo "无法从 nodejs.org 解析包名，请检查网络"; exit 1; }
  curl -fsSLo /tmp/node.tar.xz "https://nodejs.org/dist/latest-v22.x/${NODE_FILE}"
  mkdir -p /opt
  tar -xJf /tmp/node.tar.xz -C /opt
  mv "/opt/${NODE_FILE%.tar.xz}" /opt/node
  ln -sf /opt/node/bin/node /usr/local/bin/node
  ln -sf /opt/node/bin/npm  /usr/local/bin/npm
  rm -f /tmp/node.tar.xz
fi
log "node $(node -v)"

# ------------------------------------------------------------------ venv
if [ ! -x /opt/dt/bin/python ]; then
  log "创建虚拟环境 /opt/dt"
  python3 -m venv /opt/dt
fi
/opt/dt/bin/pip install -U --no-cache-dir pip wheel setuptools >/dev/null

case "$MODE" in
  minimal)
    EXTRAS="server,providers,web"
    log "安装 deeptutor[${EXTRAS}] —— Web 界面 + 聊天，不含知识库/向量检索"
    ;;
  full)
    EXTRAS="full"
    log "安装 deeptutor[full] —— 全模块。faiss/PyMuPDF 等若失败见 docs/04"
    ;;
  *)
    echo "未知模式 $MODE"; exit 1 ;;
esac

/opt/dt/bin/pip install -U --no-cache-dir "deeptutor[${EXTRAS}]"

ln -sf /opt/dt/bin/deeptutor /usr/local/bin/deeptutor
log "已安装：$(deeptutor --help 2>/dev/null | head -1 || echo 'deeptutor 已就位')"
INNER_SCRIPT
chmod +x "$INNER"

log "开始容器内安装（会比较久，请保持 Termux 在前台并避免锁屏）"
termux-wake-lock 2>/dev/null || true
proot-distro login "$DISTRO" -- bash /opt/dt-provision.sh "$MODE"

cat <<'DONE'

============================================================
安装完成。接下来：

  1) 初始化配置（交互式，选端口与模型 provider）：
       bash setup-deeptutor.sh init

  2) 启动服务：
       bash setup-deeptutor.sh start
     （保持 Termux 运行；也可加 --detach 让它后台跑）

  3) 手机 App 里填：
       http://127.0.0.1:3782

  提示：
   * 首次启动要初始化目录，可能等 1-2 分钟
   * 想省电可停掉；想常驻就去系统设置里把 Termux 的电池优化关掉
   * 出问题先看 http://127.0.0.1:3782 能不能打开
============================================================
DONE
