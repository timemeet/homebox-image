#!/bin/bash
# 下载第三方 APK 并校验 (清单见 APK-MANIFEST.md)
# 用法: bash download-apks.sh [输出目录,默认 ./downloads]
set -euo pipefail
DIR="${1:-downloads}"
mkdir -p "$DIR"
cd "$DIR"

dl() {  # dl <url> <sha256> <file>
  local url="$1" want="$2" f="$3"
  [ -f "$f" ] || curl -L --fail -o "$f" "$url"
  local got
  got=$(shasum -a 256 "$f" | cut -d' ' -f1)
  if [ "$got" = "$want" ]; then
    echo "OK   $f ($want)"
  else
    echo "FAIL $f got=$got"; rm -f "$f"; return 1
  fi
}

dl https://github.com/weekdayjast/MiracastReceiver/releases/download/v1.2.17/miracast-receiver-v1.2.17-armeabi-v7a.apk \
   dd79781bb75778a77ecf673d7dafa4cbf7063e396425a1a608230e27b105b6a2 \
   miracast-receiver-v1.2.17-armeabi-v7a.apk

dl https://github.com/weenas/castbay/releases/download/v1.11.0/CastBay-1.11.0.apk \
   fc8a480695995d3c30a89e0d272c5460123e1bc9a2c647677e8a27c1e886ff00 \
   CastBay-1.11.0.apk

echo "完成。"
