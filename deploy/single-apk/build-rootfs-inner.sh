#!/usr/bin/env bash
# =============================================================================
# 在 arm64 的 Debian bookworm 容器里构建 rootfs（由 CI 用 docker run 调用）
#
# 为什么在 arm64 容器里构建：CI 主机是 x86_64，直接 debootstrap arm64 需要
# qemu binfmt + chroot 折腾；用 arm64v8/debian 容器最省事，产物天然是 aarch64。
#
# 产物：
#   $OUT/rootfs.tar.gz   Debian + python3 + node22 + deeptutor（内含 /opt/deeptutor/start.sh）
#   $OUT/rootfs.sha256   校验和（App 解压后会核对）
# =============================================================================
set -euo pipefail

OUT="${OUT:-/out}"
DEEPTUTOR_EXTRAS="${DEEPTUTOR_EXTRAS:-server,providers,web}"
DEEPTUTOR_PIP_INDEX="${DEEPTUTOR_PIP_INDEX:-}"

log() { printf '\033[36m==>\033[0m %s\n' "$*"; }
export DEBIAN_FRONTEND=noninteractive

log "apt 依赖"
# qemu 模拟下网络与锁容易抖，加退避重试
for attempt in 1 2 3; do
  apt-get update -qq -o Acquire::Retries=3 && break || sleep 5
done
apt-get install -y --no-install-recommends -o Acquire::Retries=3 \
  python3 python3-venv python3-dev build-essential pkg-config \
  ca-certificates curl xz-utils procps tzdata

if [ -n "$DEEPTUTOR_PIP_INDEX" ]; then
  PIP_ARGS=(-i "$DEEPTUTOR_PIP_INDEX")
else
  PIP_ARGS=()
fi

log "Node 22 (linux-arm64)"
NODE_FILE="$(curl -fsSL https://nodejs.org/dist/latest-v22.x/ \
  | grep -oE 'node-v22[0-9.]+-linux-arm64\.tar\.xz' | head -1 || true)"
[ -n "$NODE_FILE" ] || { echo "无法解析 Node 包名"; exit 1; }
curl -fsSLo /tmp/node.tar.xz "https://nodejs.org/dist/latest-v22.x/${NODE_FILE}"
mkdir -p /opt
tar -xJf /tmp/node.tar.xz -C /opt
mv "/opt/${NODE_FILE%.tar.xz}" /opt/node
ln -sf /opt/node/bin/node /usr/local/bin/node
node -v

log "python venv + deeptutor[${DEEPTUTOR_EXTRAS}]"
python3 -m venv /opt/deeptutor
/opt/deeptutor/bin/pip install -U --no-cache-dir pip wheel "${PIP_ARGS[@]}"
/opt/deeptutor/bin/pip install --no-cache-dir "${PIP_ARGS[@]}" "deeptutor[${DEEPTUTOR_EXTRAS}]"

log "写启动脚本 /opt/deeptutor/start.sh"
cat > /opt/deeptutor/start.sh <<'START'
#!/bin/bash
set -e
export HOME=/root
export PATH=/opt/node/bin:/opt/deeptutor/bin:/usr/local/bin:/usr/bin:/bin
export LANG=C.UTF-8
# 端口固定成前端默认值，App 端就是按 3782 探测就绪
exec /opt/deeptutor/bin/deeptutor start --no-browser
START
chmod +x /opt/deeptutor/start.sh

log "注入 sitecustomize.py（Android 的 /proc 限制会让 psutil 抛 AccessDenied）"
cat > /opt/deeptutor/lib/python3.11/site-packages/sitecustomize.py <<'PATCH'
# 由 DeepTutor Mobile 注入：Android 的 /proc 限制会让 psutil 抛 AccessDenied，
# 导致 deeptutor 后端在 worker_identity 阶段启动失败（Backend exited with code 3）。
try:
    import psutil
    _dt_orig_create_time = psutil.Process.create_time
    def _dt_safe_create_time(self, *args, **kwargs):
        try:
            return _dt_orig_create_time(self, *args, **kwargs)
        except Exception:
            return 0.0
    psutil.Process.create_time = _dt_safe_create_time
except Exception:
    pass
PATCH

log "直接给 worker_identity.py 打补丁（不依赖 sitecustomize 是否被加载）"
WID=/opt/deeptutor/lib/python3.11/site-packages/deeptutor/runtime/coordination/worker_identity.py
if [ -f "$WID" ]; then
  python3 - "$WID" <<'PYWID'
import sys, pathlib
p = pathlib.Path(sys.argv[1])
code = p.read_text(encoding="utf-8")
old = "    born = psutil.Process().create_time()"
new = ("    try:\n"
       "        born = psutil.Process().create_time()\n"
       "    except Exception:\n"
       "        born = 0.0")
if old in code:
    p.write_text(code.replace(old, new), encoding="utf-8")
    print("patched worker_identity.py")
else:
    print("worker_identity.py 未匹配（已打过补丁或上游改过）")
PYWID
else
  echo "未找到 $WID"
fi
log "清理以压缩体积"
apt-get clean
rm -rf /var/lib/apt/lists/* /tmp/* /root/.cache
find / -xdev -name '__pycache__' -type d -prune -exec rm -rf {} + 2>/dev/null || true
find / -xdev -name '*.pyc' -delete 2>/dev/null || true
du -sh /opt /usr/lib/python3* 2>/dev/null || true

mkdir -p "$OUT"
log "打包（排除 /proc /sys /dev /out）"
tar -czf "$OUT/rootfs.tar.gz" \
  --numeric-owner \
  --exclude=./proc --exclude=./sys --exclude=./dev \
  --exclude=./out --exclude=./run --exclude=./tmp \
  -C / .
sha256sum "$OUT/rootfs.tar.gz" | awk '{print $1}' > "$OUT/rootfs.sha256"
log "完成：$(du -h "$OUT/rootfs.tar.gz" | cut -f1)，sha256=$(cat "$OUT/rootfs.sha256")"
