#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/../.."
export JAVA_HOME="$(/usr/libexec/java_home -v 21)"
export PATH="$JAVA_HOME/bin:$PATH"
sdk="$HOME/Library/Android/sdk"
bt="$sdk/build-tools/36.0.0"
api="$sdk/platforms/android-36/android.jar"
mkdir -p build/device/{classes,dex}
javac --release 17 -cp "$api" -encoding UTF-8 -d build/device/classes tests/xiaomi/RealDevice.java
jar --create --file build/device/test.jar -C build/device/classes .
"$bt/d8" --release --lib "$api" --min-api 28 --output build/device/dex build/device/test.jar
"$bt/aapt2" link --manifest tests/xiaomi/AndroidManifest.xml -I "$api" -A build/device/assets -o build/device/base.apk
(cd build/device/dex && zip -q ../base.apk classes.dex)
"$bt/zipalign" -f 4 build/device/base.apk build/device/aligned.apk
"$bt/apksigner" sign --ks "$HOME/.android/debug.keystore" --ks-key-alias androiddebugkey --ks-pass pass:android --out build/TingXu-DeviceCheck.apk build/device/aligned.apk
for apk in build/TingXu*.apk; do "$bt/apksigner" verify --print-certs "$apk" | grep 'certificate SHA-256 digest'; done
