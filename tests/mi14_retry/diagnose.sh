#!/bin/bash
set -euo pipefail
umask 077
cd "$HOME/Documents/ChatGPT/灵感/TingXu/build"
adb="$HOME/Library/Android/sdk/platform-tools/adb"
phone(){ "$adb" -d "$@"; }
diag(){
 date '+%F %T %Z'
 [[ "$(phone shell getprop ro.product.device | tr -d '\r')" = houji ]] || { echo '未连接小米14';return 1; }
 echo '仅诊断听叙，不重启任务'
 phone shell dumpsys activity activities | grep -E 'mResumedActivity|topResumedActivity|mLastPausedActivity' | grep 'cn.tingxu.lab' | head -4 || true
 phone shell dumpsys activity processes | grep 'cn.tingxu.lab'|head -14 || true
 phone shell dumpsys power |grep -E 'mWakefulness=' |head -1 || true
 p="$(phone shell pidof -s cn.tingxu.lab |tr -d '\r')" || true
 if [[ "$p" =~ ^[0-9]+$ ]]; then
   echo "App PID $p"
   phone shell dumpsys meminfo cn.tingxu.lab | grep -E 'TOTAL PSS|TOTAL RSS|Native Heap|Dalvik Heap' || true
   phone shell logcat -d --pid="$p" -t 1000 | grep -iE 'AndroidRuntime|FATAL EXCEPTION|anr in cn.tingxu|linker|onnx|Instrumentation|Permission Denial' | tail -28 || true
   phone shell top -b -n 1 -p "$p" |grep 'tingxu' || true
 fi
 echo '最近的听叙进程退出记录'
 phone shell dumpsys activity exit-info cn.tingxu.lab | grep -E 'ApplicationExitInfo|timestamp=|reason=|subreason=|description=|importance=|status=|process=cn.tingxu.lab|pss=' | head -65 || true
 echo '听叙的异常栈及退出原因'
 phone shell logcat -d -b crash -v threadtime | awk '
  /FATAL EXCEPTION|\*\*\* \*\*\* \*\*\*/{hit=0}
  /Process: cn[.]tingxu[.]lab[, ]|Cmdline: cn[.]tingxu[.]lab|>>> cn[.]tingxu[.]lab <<</{hit=1;pid=$3;left=80}
  hit && $3==pid && left-->0{print}
 ' | tail -110 || true
 phone shell logcat -d -b events -v brief -s am_proc_start am_proc_died am_kill am_crash am_anr am_low_memory | grep -F 'cn.tingxu.lab' | tail -20 || true
 echo '诊断完成' 
}
diag 2>&1 | tee "小米14-听叙诊断.txt"
