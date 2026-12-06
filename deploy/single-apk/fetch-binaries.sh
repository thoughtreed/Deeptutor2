#!/usr/bin/env bash
# =============================================================================
# 为「单 APK」准备两个可执行体（放到 app/src/main/jniLibs/arm64-v8a/）：
#
#   libproot.so         PRoot，aarch64/bionic 构建
#   libtermuxexec.so    exec 拦截器（termux-exec），让 app 私有目录里的 ELF
#                       能通过 /system/bin/linker64 执行，绕过 Android 10+ 的 W^X
#
# 为什么改名叫 lib*.so：Android 只允许从 APK 的 nativeLibraryDir 直接执行可执行文件，
# 而 nativeLibraryDir 里放的是 lib*.so。系统安装时会自动赋予可执行权限。
# （NetHunter Rootless 等无 root 发行版用的是同一套做法。）
#
# ⚠️ 这是**骨架**：默认走「用 termux-packages 的构建镜像现场编译」这条路，
#    CI 上首次运行会下载 toolchain，耗时较长；版本漂移时按注释改包名即可。
# =============================================================================
set -euo pipefail

DEST="${DEST:-$(cd "$(dirname "$0")/../.." && pwd)/app/src/main/jniLibs/arm64-v8a}"
WORK="${WORK:-$(mktemp -d)}"
log() { printf '\033[36m==>\033[0m %s\n' "$*"; }

mkdir -p "$DEST" "$WORK"

# 在 termux-packages 官方构建镜像里编一个包，并把 .deb 拷回 $WORK。
# 镜像内的目录布局各版本略有差异，所以这里带多路径探测 + 兜底 find。
build_in_termux_image() {
  local pkg="$1"
  docker run --rm -v "$WORK:/artifacts" \
    ghcr.io/termux/package-builder:latest \
    bash -lc "
      set -e
      for d in /home/builder/termux-packages /root/termux-packages /termux-packages \$(pwd); do
        if [ -x \"\$d/scripts/build-package.sh\" ]; then cd \"\$d\"; break; fi
      done
      echo \"cwd=\$(pwd)\"
      ./scripts/build-package.sh $pkg
      for f in output/*.deb; do [ -f \"\$f\" ] && cp -v \"\$f\" /artifacts/; done
      if ! ls /artifacts/*.deb >/dev/null 2>&1; then
        find / -maxdepth 5 -name '${pkg}*.deb' -exec cp -v {} /artifacts/ \\; 2>/dev/null || true
      fi
    "
}

# ---------------------------------------------------------------- 1) 取 proot
# 路径 A：直接提供预编译产物（推荐，可控）
if [ -n "${PROOT_BIN:-}" ]; then
  log "使用外部提供的 PROOT_BIN=$PROOT_BIN"
  cp "$PROOT_BIN" "$DEST/libproot.so"
else
  log "用 termux-packages 镜像构建 proot（首次会拉 toolchain，耗时长）"
  build_in_termux_image proot || { echo "termux-packages 构建失败：可改用 -e PROOT_BIN=<预编译 proot>"; exit 1; }

  DEB="$(ls "$WORK"/proot_*.deb | head -1)"
  [ -n "$DEB" ] || { echo "没找到 proot deb"; exit 1; }
  dpkg-deb -x "$DEB" "$WORK/proot-root"
  PROOT_PATH="$(find "$WORK/proot-root" -path '*/bin/proot' | head -1)"
  [ -n "$PROOT_PATH" ] || { echo "deb 里没有 bin/proot"; exit 1; }
  cp "$PROOT_PATH" "$DEST/libproot.so"
fi
chmod 0755 "$DEST/libproot.so"

# ------------------------------------------------- 2) 取 proot 的 loader（若随包提供）
LOADER_SRC=""
if [ -d "${WORK}/proot-root" ]; then
  LOADER_SRC="$(find "$WORK/proot-root" -name 'loader' -path '*proot*' | head -1 || true)"
fi
if [ -n "${LOADER_SRC:-}" ]; then
  log "找到 proot loader：$LOADER_SRC（打包时作为 asset 存放）"
  mkdir -p "$(dirname "$0")/loader"
  cp "$LOADER_SRC" "$(dirname "$0")/loader/loader"
  chmod 0755 "$(dirname "$0")/loader/loader"
else
  log "未找到 loader：若启动时报 'proot: cannot open loader'，说明这个 proot 需要"
  log "内置 loader，请检查 termux-packages 是否有单独的 proot-loader 包，或改从 termux 官方 deb 提取"
fi

# --------------------------------------------------------- 3) 取 termux-exec
if [ -n "${TERMUX_EXEC_LIB:-}" ]; then
  log "使用外部提供的 TERMUX_EXEC_LIB=$TERMUX_EXEC_LIB"
  cp "$TERMUX_EXEC_LIB" "$DEST/libtermuxexec.so"
else
  log "构建 termux-exec（W^X 拦截器）"
  build_in_termux_image termux-exec || { echo "termux-exec 构建失败：可改用 -e TERMUX_EXEC_LIB=<预编译 libtermux-exec.so>"; exit 1; }

  DEB2="$(ls "$WORK"/termux-exec_*.deb | head -1)"
  [ -n "$DEB2" ] || { echo "没找到 termux-exec deb"; exit 1; }
  dpkg-deb -x "$DEB2" "$WORK/te-root"
  LIB="$(find "$WORK/te-root" -name 'libtermux-exec*.so*' | head -1)"
  [ -n "$LIB" ] || { echo "deb 里没有 libtermux-exec.so"; exit 1; }
  cp "$LIB" "$DEST/libtermuxexec.so"
  chmod 0755 "$DEST/libtermuxexec.so"
fi

log "产物："
ls -l "$DEST"
log "自检：file 输出应为 ARM aarch64（ELF 64-bit LSB）"
file "$DEST"/*.so 2>/dev/null || true
