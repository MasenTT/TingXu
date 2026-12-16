#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/../.."
export JAVA_HOME="$(/usr/libexec/java_home -v 21)"
export PATH="$JAVA_HOME/bin:$PATH"
sdk="$HOME/Library/Android/sdk"
bt="$sdk/build-tools/36.0.0"
api="$sdk/platforms/android-36/android.jar"
mkdir -p build/mi14_retry/{classes,dex,assets}
cp build/device/assets/* build/mi14_retry/assets/
javac --release 17 -cp "$api" -encoding UTF-8 -d build/mi14_retry/classes tests/mi14_retry/RealDevice.java
jar --create --file build/mi14_retry/test.jar -C build/mi14_retry/classes .
"$bt/d8" --release --lib "$api" --min-api 28 --output build/mi14_retry/dex build/mi14_retry/test.jar
"$bt/aapt2" link --manifest tests/mi14_retry/AndroidManifest.xml -I "$api" -A build/mi14_retry/assets -o build/mi14_retry/base.apk
(cd build/mi14_retry/dex && zip -q ../base.apk classes.dex)
"$bt/zipalign" -f 4 build/mi14_retry/base.apk build/mi14_retry/aligned.apk
"$bt/apksigner" sign --ks "$HOME/.android/debug.keystore" --ks-key-alias androiddebugkey --ks-pass pass:android --out build/TingXu-DeviceCheck-v2.apk build/mi14_retry/aligned.apk
for apk in build/TingXu*.apk; do "$bt/apksigner" verify --print-certs "$apk" | grep 'certificate SHA-256 digest'; done
