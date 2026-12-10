#!/usr/bin/env bash
# =============================================================================
# Linux 版构建脚本（CI 用），等价于仓库根目录的 build-apk.ps1
#
# 相对 Windows 版多两件事：
#   1. 把 app/src/main/assets/ 打包进去（rootfs.tar.gz 就放这里）
#   2. 把 app/src/main/jniLibs/arm64-v8a/lib*.so 放进 APK 的 lib/arm64-v8a/
#      （nativeLibraryDir 里放的就是这些文件，系统会赋予可执行权限）
#
# 用法：
#   ANDROID_SDK_ROOT=/opt/android-sdk ./build-apk-linux.sh [VersionName] [VersionCode]
# =============================================================================
set -euo pipefail

VERSION_NAME="${1:-1.4.2}"
VERSION_CODE="${2:-26}"
SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
APP="$ROOT/app"
SRC="$APP/src/main"
BUILD="$ROOT/build-linux"
DIST="$ROOT/dist"
PASS="${DEEPTUTOR_KEYSTORE_PASS:-deeptutor-mobile}"
KS="$ROOT/keystore/deeptutor-release.jks"

log() { printf '\033[36m==>\033[0m %s\n' "$*"; }
die() { printf '\033[31mERROR:\033[0m %s\n' "$*" >&2; exit 1; }

[ -n "$SDK" ] || die "请设置 ANDROID_SDK_ROOT"

# 固定用 34 这套工具链：CI runner 自带的 SDK 里可能还有 preview 平台（如 android-37 标为 DEV），
# 若取"最高版本"会把 APK 的 compileSdk 漂到 preview 上，构建结果不可复现。
pick() {
  local dir="$1" prefer="$2" pattern="$3"
  if [ -d "$SDK/$dir/$prefer" ]; then echo "$SDK/$dir/$prefer"; return; fi
  find "$SDK/$dir" -maxdepth 1 -type d -name "$pattern" 2>/dev/null | sort -V | tail -1
}
BT="$(pick build-tools 34.0.0 '3*')"
PLAT="$(pick platforms android-34 'android-*')"
[ -n "$BT" ] || die "找不到 build-tools"
[ -n "$PLAT" ] || die "找不到 platforms/android-*"
ANDROID_JAR="$PLAT/android.jar"
[ -f "$ANDROID_JAR" ] || die "找不到 $ANDROID_JAR"
for t in aapt2 d8 zipalign apksigner; do
  [ -e "$BT/$t" ] || [ -e "$BT/$t.bat" ] || die "缺少 $BT/$t"
done

rm -rf "$BUILD"; mkdir -p "$BUILD" "$DIST" "$ROOT/keystore"

if [ ! -f "$KS" ]; then
  log "生成签名密钥"
  keytool -genkeypair -keystore "$KS" -alias deeptutor -keyalg RSA -keysize 2048 \
    -validity 10950 -storepass "$PASS" -keypass "$PASS" \
    -dname "CN=DeepTutor Mobile, OU=Community Client, O=DeepTutor Mobile, L=Hong Kong, C=CN"
fi

log "注入 package 到临时 Manifest"
sed 's#<manifest xmlns:android="http://schemas.android.com/apk/res/android">#<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.deeptutor.mobile">#' \
  "$SRC/AndroidManifest.xml" > "$BUILD/AndroidManifest.xml"
grep -q 'package="com.deeptutor.mobile"' "$BUILD/AndroidManifest.xml" || die "Manifest 注入失败"

log "aapt2 compile"
"$BT/aapt2" compile --dir "$SRC/res" -o "$BUILD/res.zip"

LINK_ARGS=(link -o "$BUILD/base.apk" -I "$ANDROID_JAR"
  --manifest "$BUILD/AndroidManifest.xml" --java "$BUILD/gen"
  -R "$BUILD/res.zip" --auto-add-overlay
  --min-sdk-version 29 --target-sdk-version 34
  --version-code "$VERSION_CODE" --version-name "$VERSION_NAME")
if [ -d "$SRC/assets" ]; then
  log "包含 assets（$(du -sh "$SRC/assets" | cut -f1)）"
  LINK_ARGS+=(-A "$SRC/assets")
fi
mkdir -p "$BUILD/gen"
log "aapt2 link"
"$BT/aapt2" "${LINK_ARGS[@]}"

log "javac"
mkdir -p "$BUILD/classes"
find "$SRC/java" "$BUILD/gen" -name '*.java' > "$BUILD/sources.txt"
javac -encoding UTF-8 -source 11 -target 11 -nowarn \
  -classpath "$ANDROID_JAR" -d "$BUILD/classes" @"$BUILD/sources.txt"

log "d8"
mkdir -p "$BUILD/dex"
find "$BUILD/classes" -name '*.class' > "$BUILD/classes.txt"
"$BT/d8" --release --lib "$ANDROID_JAR" --min-api 29 --output "$BUILD/dex" @"$BUILD/classes.txt"

log "写入 classes.dex 与 native 库"
python3 - "$BUILD/base.apk" "$BUILD/dex/classes.dex" "$SRC/jniLibs" <<'PY'
import os, sys, zipfile
apk, dex, jni = sys.argv[1], sys.argv[2], sys.argv[3]
with zipfile.ZipFile(apk, "a", zipfile.ZIP_DEFLATED) as z:
    z.write(dex, "classes.dex")
    if os.path.isdir(jni):
        for abi in sorted(os.listdir(jni)):
            d = os.path.join(jni, abi)
            if not os.path.isdir(d):
                continue
            for f in sorted(os.listdir(d)):
                p = os.path.join(d, f)
                if os.path.isfile(p) and f.endswith(".so"):
                    z.write(p, "lib/%s/%s" % (abi, f))
                    print("  + lib/%s/%s" % (abi, f))
PY

log "zipalign + 签名"
"$BT/zipalign" -p -f 4 "$BUILD/base.apk" "$BUILD/aligned.apk"
FINAL="$DIST/DeepTutor-Mobile-v${VERSION_NAME}.apk"
"$BT/apksigner" sign --ks "$KS" --ks-key-alias deeptutor \
  --ks-pass "pass:$PASS" --key-pass "pass:$PASS" \
  --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true \
  --out "$FINAL" "$BUILD/aligned.apk"
"$BT/apksigner" verify --verbose --min-sdk-version 21 "$FINAL" | head -5

log "完成：$FINAL（$(du -h "$FINAL" | cut -f1)）"
sha256sum "$FINAL"
