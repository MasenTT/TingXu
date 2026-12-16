#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/../.."
export JAVA_HOME="$(/usr/libexec/java_home -v 21)"
export PATH="$JAVA_HOME/bin:$PATH"
sdk="$HOME/Library/Android/sdk"
bt="$sdk/build-tools/36.0.0"
api="$sdk/platforms/android-36/android.jar"
mkdir -p build/mi14_v3/{classes,dex,assets}
cp build/device/assets/{mandarin.wav,group.wav,stereo.m4a,mono.mp3} build/mi14_v3/assets/
ffmpeg -y -v error -i tests/zh.wav -filter_complex '[0:a]asplit=2[a][b];[a]apad=pad_dur=3[l];[b]adelay=2700[r];[l][r]amerge=inputs=2[out]' -map '[out]' -ar 16000 -ac 2 build/mi14_v3/assets/overlap.wav
javac --release 17 -cp "$api" -encoding UTF-8 -d build/mi14_v3/classes tests/mi14_v3/RealDevice.java
jar --create --file build/mi14_v3/test.jar -C build/mi14_v3/classes .
"$bt/d8" --release --lib "$api" --min-api 28 --output build/mi14_v3/dex build/mi14_v3/test.jar
"$bt/aapt2" link --manifest tests/mi14_v3/AndroidManifest.xml -I "$api" -A build/mi14_v3/assets -o build/mi14_v3/base.apk
(cd build/mi14_v3/dex && zip -q ../base.apk classes.dex)
"$bt/zipalign" -f 4 build/mi14_v3/base.apk build/mi14_v3/aligned.apk
"$bt/apksigner" sign --ks "$HOME/.android/debug.keystore" --ks-key-alias androiddebugkey --ks-pass pass:android --out build/TingXu-DeviceCheck-v3.apk build/mi14_v3/aligned.apk
for apk in build/TingXu-DeviceCheck-v3.apk build/TingXu-Lab-0.2.2-arm64.apk; do "$bt/apksigner" verify --print-certs "$apk" | grep 'certificate SHA-256 digest'; done
