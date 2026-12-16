#!/bin/bash
set -euo pipefail
umask 077
cd "$(dirname "$0")"
if [[ -d ../../build && -f ../../build/TingXu-Lab-0.2.3-arm64.apk ]]; then cd ../../build; fi
adb="${ADB:-$HOME/Library/Android/sdk/platform-tools/adb}"
apk=TingXu-Lab-0.2.3-arm64.apk
testapk=TingXu-DeviceCheck-v4.apk
[[ -f "$apk" && -f "$testapk" ]] || { echo '请将两个 APK 和脚本放在同一目录';exit 1; }
echo "2dc70391ed8b521bcd0fc20e51b0c1f21f0fc67a790ce1bbdfc8f72b4e3a4d15  $apk" | shasum -a256 -c -
[[ "$("$adb" shell getprop ro.product.device | tr -d '\r')" == houji ]] || { echo '需要唯一的小米 14 设备，可用 ANDROID_SERIAL 指定';exit 1; }
"$adb" install -r "$apk"
"$adb" install -r -t "$testapk"
"$adb" shell dumpsys package cn.tingxu.lab | grep -F 'versionName=0.2.3-lab'
log="TingXu-023-$(date +%Y%m%d-%H%M%S).log"
python3 - "$adb" <<'END' 2>&1 | tee "$log"
import sys,subprocess
try:
    sys.exit(subprocess.run([sys.argv[1],"shell","am","instrument","-w","-r","cn.tingxu.lab.devicecheck/.RealDevice"],timeout=360).returncode)
except subprocess.TimeoutExpired:
    print("TX TIMEOUT 360s")
    sys.exit(124)
END
[[ "$(grep -c 'TX PASS ' "$log")" == 7 ]] && grep -q 'TX SUMMARY 7/7' "$log" && grep -q 'INSTRUMENTATION_CODE: -1' "$log" && ! grep -Eq 'TX (ABORT|FAIL|TIMEOUT)|INSTRUMENTATION_FAILED' "$log" || { echo '自动检查未通过，按说明从首页复测';exit 1; }
echo '7 个公开及合成样本通过。仍需单独验收实际录音。'
