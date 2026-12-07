#!/usr/bin/env bash
# =============================================================================
# 为「单 APK」准备运行时二进制（放进 app/src/main/jniLibs/arm64-v8a/）：
#
#   libproot.so         PRoot（aarch64/bionic）
#   libprootloader.so   PRoot 的 loader —— 关键：放在 nativeLibraryDir 就能被 exec，
#                       于是 proot 派生子进程时不必再借助 W^X 拦截器
#   libtermuxexec.so    （可选）termux-exec 的 LD_PRELOAD 拦截器，兜底用
#
# 为什么改名叫 lib*.so：Android 只允许执行 APK 的 nativeLibraryDir 里的 lib*.so，
# 系统安装时会自动赋予可执行权限（Android 10+ 的 W^X 限制的就是 app 私有目录）。
#
# 取包策略（按可靠性排序）：
#   1. 环境变量 PROOT_BIN / PROOT_LOADER_BIN / TERMUX_EXEC_LIB 直接指定
#   2. 从 Termux 官方 apt 仓库下载 deb 解包（快、确定、无需 toolchain）
#   3. 退而求其次：在 termux-packages 镜像里现编
# =============================================================================
set -euo pipefail

DEST="${DEST:-$(cd "$(dirname "$0")/../.." && pwd)/app/src/main/jniLibs/arm64-v8a}"
WORK="${WORK:-$(mktemp -d)}"
REPO="https://packages.termux.dev/apt/termux-main"
INDEX="$REPO/dists/stable/main/binary-aarch64/Packages"

log()  { printf '\033[36m==>\033[0m %s\n' "$*"; }
warn() { printf '\033[33m注意:\033[0m %s\n' "$*"; }

mkdir -p "$DEST" "$WORK"

# 查询某个包在仓库里的 deb 相对路径
deb_path() {
  local pkg="$1"
  curl -fsSL "$INDEX" -o "$WORK/Packages" || return 1
  awk -v want="$pkg" '
    BEGIN { RS=""; FS="\n" }
    {
      pkgname=""; fn=""
      for (i = 1; i <= NF; i++) {
        if ($i ~ /^Package: /) { pkgname = substr($i, 10) }
        if ($i ~ /^Filename: /) { fn = substr($i, 11) }
      }
      if (pkgname == want && fn != "") { print fn; exit }
    }' "$WORK/Packages"
}

fetch_and_extract() {
  local pkg="$1" outdir="$2"
  local rel
  rel="$(deb_path "$pkg")" || true
  if [ -z "${rel:-}" ]; then
    warn "仓库索引里找不到包 $pkg"
    return 1
  fi
  log "下载 $pkg -> $rel"
  curl -fsSL "$REPO/$rel" -o "$WORK/$pkg.deb"
  mkdir -p "$outdir"
  dpkg-deb -x "$WORK/$pkg.deb" "$outdir"
  return 0
}

# ---------------------------------------------------------------- 1) proot
if [ -n "${PROOT_BIN:-}" ]; then
  log "使用外部 PROOT_BIN"
  cp "$PROOT_BIN" "$DEST/libproot.so"
elif fetch_and_extract proot "$WORK/proot-root"; then
  SRC="$(find "$WORK/proot-root" -path '*/bin/proot' -type f | head -1)"
  [ -n "$SRC" ] && cp "$SRC" "$DEST/libproot.so" || { echo "deb 中未见 bin/proot"; exit 1; }
else
  echo "无法取得 proot：请用 -e PROOT_BIN=<预编译 proot> 指定"; exit 1
fi
chmod 0755 "$DEST/libproot.so"

# -------------------------------------------------------------- 2) loader
if [ -n "${PROOT_LOADER_BIN:-}" ]; then
  cp "$PROOT_LOADER_BIN" "$DEST/libprootloader.so"
  log "使用外部 PROOT_LOADER_BIN"
elif [ -d "$WORK/proot-root" ]; then
  # 只用 64 位的 loader（同目录还有 loader32，是给 32 位 guest 用的，arm64 不需要）
  L="$(find "$WORK/proot-root" -type f -name 'loader' | head -1 || true)"
  if [ -n "${L:-}" ]; then
    cp "$L" "$DEST/libprootloader.so"
    log "loader 来自 proot deb: $(basename "$L")"
  fi
fi
if [ -f "$DEST/libprootloader.so" ]; then
  chmod 0755 "$DEST/libprootloader.so"
else
  warn "没找到 proot 的 loader —— 若真机启动报 'cannot open loader'，见 docs/10 风险 R2"
fi

# -------------------------------------------------------- 3) termux-exec（可选）
if [ -n "${TERMUX_EXEC_LIB:-}" ]; then
  cp "$TERMUX_EXEC_LIB" "$DEST/libtermuxexec.so"
  log "使用外部 TERMUX_EXEC_LIB"
elif fetch_and_extract termux-exec "$WORK/te-root"; then
  # lib/libtermux-exec.so 是指向 -ld-preload 变体的符号链接，必须 -L 解引用；
  # 拿不到就退回真实文件名，最后再兜底任何 libtermux-exec*.so*。
  LIB="$WORK/te-root/data/data/com.termux/files/usr/lib/libtermux-exec.so"
  if [ -e "$LIB" ]; then
    cp -L "$LIB" "$DEST/libtermuxexec.so"
  else
    REAL="$(find "$WORK/te-root" -type f -name 'libtermux-exec-ld-preload.so' | head -1 || true)"
    [ -n "${REAL:-}" ] || REAL="$(find "$WORK/te-root" -type f -name 'libtermux-exec*.so*' | head -1 || true)"
    if [ -n "${REAL:-}" ]; then
      cp "$REAL" "$DEST/libtermuxexec.so"
    fi
  fi
  if [ -f "$DEST/libtermuxexec.so" ]; then
    chmod 0755 "$DEST/libtermuxexec.so"
    log "termux-exec 拦截器就位: $(stat -c%s "$DEST/libtermuxexec.so" 2>/dev/null || echo '?') bytes"
  else
    warn "termux-exec deb 里没取到 .so —— 不致命，先继续（loader 走 nativeLibraryDir 时通常不需要）"
  fi
else
  warn "termux-exec 取不到，跳过（loader 走 nativeLibraryDir 时通常不需要它）"
fi

log "产物："
ls -l "$DEST"
log "架构自检（应出现 ARM aarch64）："
file "$DEST"/*.so 2>/dev/null || true
