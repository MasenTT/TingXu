#!/bin/bash
set -euo pipefail
umask 077
cd "$(dirname "$0")/../.."
SDK="$HOME/Library/Android/sdk"
BT="$SDK/build-tools/36.0.0"
API="$SDK/platforms/android-36/android.jar"
export JAVA_HOME="$(/usr/libexec/java_home -v 21)"
export PATH="$JAVA_HOME/bin:$BT:$PATH"
APP="${1:-$PWD/build/android/app.jar}"
K="$HOME/gradle-8.9/lib"
LIB="$K/kotlin-stdlib-1.9.23.jar"
B="$PWD/build/qa511"
mkdir -p "$B/assets" "$B/dex"
cp tests/mi14_v4/fixtures/mandarin.wav "$B/assets"
for group in quote accept order; do cp build/fixtures/"$group"-*.wav "$B/assets/"; done
java -cp "$K/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -jvm-target 17 -cp "$API:$APP:$LIB" tests/review511/Bench.kt -d "$B/bench.jar"
d8 --release --lib "$API" --classpath "$APP" --classpath "$LIB" --min-api 28 --output "$B/dex" "$B/bench.jar"
aapt2 link --manifest tests/review511/AndroidManifest.xml -I "$API" -A "$B/assets" -o "$B/base.apk"
(cd "$B/dex" && zip -q ../base.apk classes.dex)
zipalign -f 4 "$B/base.apk" "$B/aligned.apk"
apksigner sign --ks "$HOME/.android/debug.keystore" --ks-key-alias androiddebugkey --ks-pass pass:android --out "$B/Bench.apk" "$B/aligned.apk"
apksigner verify "$B/Bench.apk"
