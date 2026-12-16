#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"
umask 077
adb="${ADB:-$HOME/Library/Android/sdk/platform-tools/adb}"
[[ "$("$adb" shell getprop ro.product.device | tr -d '\r')" == houji ]] || exit 1
"$adb" shell dumpsys package cn.tingxu.lab | grep -F 'versionName=0.5.1-lab'
case "${1:-}" in
  seed|verify|revoke) ;;
  *) echo 'seed 建档 / verify 核对三条 / revoke 只撤销 051 的 app_rec';exit 2;;
esac
out="fixture-$1-$(date +%Y%m%d-%H%M%S).log"
"$adb" shell am instrument -w -r -e fixture "$1"051 cn.tingxu.lab.devicecheck/.RealDevice | tee "$out"
grep -q 'INSTRUMENTATION_CODE: -1' "$out"
case "$1" in
  seed) grep -q 'TX READBACK' "$out";;
  verify) grep -q 'TX GROUPS 2+1 OK' "$out";;
  revoke) grep -q 'TX ONLY SYNTHETIC app_rec REVOKED' "$out";;
esac
