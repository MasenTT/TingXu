#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/../.."
export JAVA_HOME="$(/usr/libexec/java_home -v 21)"
export PATH="$JAVA_HOME/bin:$PATH"
sdk="$HOME/Library/Android/sdk"
bt="$sdk/build-tools/36.0.0"
api="$sdk/platforms/android-36/android.jar"
mkdir -p build/mi14_v4/{classes,dex,assets}
cp tests/mi14_v4/fixtures/* build/mi14_v4/assets/
app="$PWD/build/android/app.jar"
stdlib="$HOME/gradle-8.9/lib/kotlin-stdlib-1.9.23.jar"
javac --release 17 -cp "$api:$app:$stdlib" -encoding UTF-8 -d build/mi14_v4/classes tests/mi14_v4/RealDevice.java
jar --create --file build/mi14_v4/test.jar -C build/mi14_v4/classes .
"$bt/d8" --release --lib "$api" --classpath "$app" --classpath "$stdlib" --min-api 28 --output build/mi14_v4/dex build/mi14_v4/test.jar
"$bt/aapt2" link --manifest tests/mi14_v4/AndroidManifest.xml -I "$api" -A build/mi14_v4/assets -o build/mi14_v4/base.apk
(cd build/mi14_v4/dex && zip -q ../base.apk classes.dex)
"$bt/zipalign" -f 4 build/mi14_v4/base.apk build/mi14_v4/aligned.apk
"$bt/apksigner" sign --ks "$HOME/.android/debug.keystore" --ks-key-alias androiddebugkey --ks-pass pass:android --out build/TingXu-DeviceCheck-v4.apk build/mi14_v4/aligned.apk
for apk in build/TingXu-DeviceCheck-v4.apk build/TingXu-Lab-0.2.3-arm64.apk; do "$bt/apksigner" verify --print-certs "$apk" | grep 'certificate SHA-256 digest'; done
