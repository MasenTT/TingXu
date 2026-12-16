#!/bin/bash
# Read only. Leave app and scheduler untouched. Capture only allowlisted diagnostic messages.
set -euo pipefail
umask 077
cd "$(dirname "$0")"
adb="${ADB:-$HOME/Library/Android/sdk/platform-tools/adb}"
[[ "$("$adb" shell getprop ro.product.device | tr -d '\r')" == houji ]] || { echo '需要唯一的小米 14 设备，可用 ANDROID_SERIAL 指定';exit 1; }
"$adb" shell dumpsys package cn.tingxu.lab | grep -F 'versionName=0.5.0-lab'
start=$("$adb" shell date '+%m-%d\ %H:%M:%S' | tr -d '\r')
log="lock-050-$(date +%Y%m%d-%H%M%S).log"
{
 for delay in 0 75 105 300 480 240; do
    sleep "$delay"
    "$adb" shell date
    "$adb" shell dumpsys power |grep -E 'mWakefulness=' || true
    "$adb" shell dumpsys window policy |grep -F 'mInputRestricted=' || true
    "$adb" shell dumpsys package cn.tingxu.lab |grep -E 'User 0:.*stopped=' || true
    "$adb" shell dumpsys activity services cn.tingxu.lab |grep -E 'isForeground=true foregroundId=4320' || true
    "$adb" shell cmd jobscheduler get-job-state cn.tingxu.lab 4319 || true
 done
 "$adb" logcat -d -T "$start.000" -s TXScan:I |grep 'TXScan' || true
 "$adb" logcat -b events -d -T "$start.000" -s am_kill:I |grep 'cn.tingxu.lab' || true
} 2>&1 |tee "$log"
echo "请结合文件投放时间、锁屏状态、转写完成记录和解锁后唯一稿件核对。仅记录，不自动判定。"
