#!/bin/bash
# All device I/O here is simulated. Never connects to a real device.
set -eu
cd "$(dirname "$0")/../.."
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
mkdir -p "$tmp/Library/Android/sdk/platform-tools"
cp build/小米14-诊断并复测.command "$tmp/"
for f in build/TingXu*.apk;do ln -s "$PWD/$f" "$tmp/$(basename "$f")";done
cat > "$tmp/Library/Android/sdk/platform-tools/adb" <<'EOF'
#!/bin/bash
if [ "$1" = start-server ];then exit 0; fi
if [ "$1" = devices ];then
 echo 'List of devices attached'
 echo 'emulator-5554 device product:google'
 echo 'other device usb:3 device:other'
 echo 'TEST_ID device usb:1 device:houji'
 exit
fi
if [ "$2" = other ];then echo other;exit;fi
if [ "$2" != TEST_ID ];then exit 2;fi
shift 2
if [ "$1" = install ];then echo Success;exit;fi
if [ "$2" = getprop ];then echo houji;exit;fi
if [ "$2" = pm ];then echo "package:/test";exit;fi
if [ "$2" = am ];then
 for n in mandarin.wav mono.mp3 stereo.m4a group.wav;do echo "TX PASS $n";done
 echo "TX SUMMARY $N/4";echo "INSTRUMENTATION_CODE: -1";exit
fi
echo testonly
EOF
chmod +x "$tmp/Library/Android/sdk/platform-tools/adb"
N=4 HOME="$tmp" bash "$tmp"/*command > "$tmp/ok"
grep -q 'TX VERIFIED 4/4' "$tmp/ok"
if N=3 HOME="$tmp" bash "$tmp"/*command > "$tmp/partial";then exit 1;fi
! grep -q 'TX VERIFIED 4/4' "$tmp/partial"
echo 'Synthetic launcher tests: correct device filter, all-green and partial cases OK'
