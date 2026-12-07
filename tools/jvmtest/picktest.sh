#!/usr/bin/env bash
# 验证 build-apk-linux.sh 里的工具链选择逻辑（取优先版本，避免漂到 preview）
SDK="$1"
pick() {
  local dir="$1" prefer="$2" pattern="$3"
  if [ -d "$SDK/$dir/$prefer" ]; then echo "$SDK/$dir/$prefer"; return; fi
  find "$SDK/$dir" -maxdepth 1 -type d -name "$pattern" 2>/dev/null | sort -V | tail -1
}
echo "BT   = $(pick build-tools 34.0.0 '3*')"
echo "PLAT = $(pick platforms android-34 'android-*')"
