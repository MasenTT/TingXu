#!/bin/bash
set -euo pipefail
umask 077
cd "$(dirname "$0")"
if [[ -d ../../build && -f ../../build/TingXu-Lab-0.5.1-arm64.apk ]]; then cd ../../build; fi
adb="${ADB:-$HOME/Library/Android/sdk/platform-tools/adb}"
apk=TingXu-Lab-0.5.1-arm64.apk
testapk=TingXu-DeviceCheck-051.apk
[[ -f "$apk" && -f "$testapk" ]] || { echo '请将两个 APK 和脚本放在同一目录';exit 1; }
echo "38fed6cb8a3308dd214d672baaa1254c55f0d48c410ef1ec123b9cb66fbf25de  $apk" | shasum -a256 -c -
[[ "$("$adb" shell getprop ro.product.device | tr -d '\r')" == houji ]] || { echo '需要唯一的小米 14 设备，可用 ANDROID_SERIAL 指定';exit 1; }
"$adb" install --no-incremental -r "$apk"
"$adb" install --no-incremental -r -t "$testapk"
"$adb" shell dumpsys package cn.tingxu.lab | grep -F 'versionName=0.5.1-lab'
log="TingXu-051-$(date +%Y%m%d-%H%M%S).log"
python3 - "$adb" <<'END' 2>&1 | tee "$log"
import sys,subprocess
try:
    sys.exit(subprocess.run([sys.argv[1],"shell","am","instrument","-w","-r","cn.tingxu.lab.devicecheck/.RealDevice"],timeout=600).returncode)
except subprocess.TimeoutExpired:
    print("TX TIMEOUT 600s")
    sys.exit(124)
END
[[ "$(grep -c 'TX PASS ' "$log")" == 10 ]] && grep -q 'TX CUSTOMERS OK' "$log" && grep -q 'TX SUMMARY 10/10' "$log" && grep -q 'INSTRUMENTATION_CODE: -1' "$log" && ! grep -Eq 'TX (ABORT|FAIL|TIMEOUT)|INSTRUMENTATION_FAILED' "$log" || { echo '自动检查未通过，按说明从首页复测';exit 1; }
echo '7 个转写样本及队列、编辑、检索 3 项检查通过。仍需手测目录权限和后台。'
