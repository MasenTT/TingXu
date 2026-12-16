#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"
adb="${ADB:-$HOME/Library/Android/sdk/platform-tools/adb}"
[[ "$("$adb" shell getprop ro.product.device | tr -d '\r')" == houji ]] || { echo '仅用于小米 14';exit 1; }
root=/sdcard/000-TingXu-Accept-051
assets=fixtures
if [[ ! -d "$assets" ]];then assets=../mi14_v4/fixtures;fi
function push_fixture() {
    if "$adb" shell test -e "$root/$2"; then echo "保留现有文件 $2"; return; fi
    "$adb" push "$assets/$1" "$root/$2"
}
case "${1:-}" in
    seed)
        for d in recorder call_rec app_rec; do "$adb" shell mkdir -p "$root/$d"; done
        push_fixture mandarin.wav recorder/history.wav
        push_fixture mono.mp3 call_rec/history.mp3
        push_fixture stereo.m4a app_rec/wechat-history.m4a
        echo '请在听叙设置里依次授权这三个子目录。确认历史 3 条，没有自动转写后再执行 new。'
        ;;
    new)
        push_fixture mandarin.wav recorder/new.wav
        push_fixture dual-mono.wav call_rec/new.wav
        push_fixture stereo-known.wav app_rec/wechat-new.wav
        push_fixture mono.mp3 app_rec/unclassified.mp3
        echo '预期 3 个新任务。unclassified.mp3 只在历史页待确认。'
        ;;
    clients)
        push_fixture dual-mono.wav call_rec/13900000511_20261215133000.wav
        push_fixture stereo-known.wav app_rec/wechat_Lin051_20261215133300.wav
        push_fixture mandarin.wav call_rec/13900000513_20261215133400.wav
        ;;
    periodic) push_fixture mandarin.wav recorder/periodic-051.wav ;;
    recovery) push_fixture mono.mp3 recorder/recovery-051.mp3 ;;
    background)
        push_fixture group.wav recorder/background.wav
        ;;
    *) echo '用法：bash samples-051.sh seed | clients | new | background | periodic | recovery'; exit 1;;
esac
