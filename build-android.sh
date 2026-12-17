#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"
umask 077
export JAVA_HOME="$(/usr/libexec/java_home -v 21)"
export PATH="$JAVA_HOME/bin:$PATH"
SDK="$HOME/Library/Android/sdk"
BT="$SDK/build-tools/36.0.0"
JAR="$SDK/platforms/android-36/android.jar"
NDK="$SDK/ndk/28.2.13676358/toolchains/llvm/prebuilt/darwin-x86_64"
KLIB="$HOME/gradle-8.9/lib"
STDLIB="$KLIB/kotlin-stdlib-1.9.23.jar"
B="$PWD/build/android"
LIB="$B/lib/arm64-v8a"
mkdir -p "$LIB" "$B/dex" "$B/assets"
cp vendor/arm64/*so "$LIB/"
cp "$NDK/sysroot/usr/lib/aarch64-linux-android/libc++_shared.so" "$LIB/"
"$NDK/bin/aarch64-linux-android28-clang++" -std=c++17 -O2 -Wall -Wextra -fPIC -shared -Ivendor/include engine/{inference,jni}.cpp -Lvendor/arm64 -lsherpa-onnx-c-api -Wl,--no-undefined -Wl,-z,max-page-size=16384 -o "$LIB/libtingxu.so"
"$NDK/bin/llvm-strip" --strip-unneeded "$LIB/libc++_shared.so" "$LIB/libtingxu.so"
java -cp "$KLIB/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -jvm-target 17 -cp "$JAR:$STDLIB" mobile/src -d "$B/app.jar"
"$BT/d8" --release --min-api 28 --lib "$JAR" --output "$B/dex" "$B/app.jar" "$STDLIB"
"$BT/aapt2" compile --dir mobile/res -o "$B/res.zip"
"$BT/aapt2" link -I "$JAR" --manifest mobile/AndroidManifest.xml -o "$B/base.apk" "$B/res.zip"
cd "$B"
cp dex/classes.dex .
zip -q base.apk classes.dex lib/arm64-v8a/*.so
mkdir -p assets/models
cp ../../models/{asr.onnx,embedding.onnx,segment.onnx,vad.onnx,tokens.txt} assets/models/
if [[ -f ../../models/punct.onnx ]]; then
  cp ../../models/punct.onnx assets/models/
else
  rm -f assets/models/punct.onnx
fi
zip -q -1 base.apk assets/models/*
"$BT/zipalign" -f -P 16 4 base.apk aligned.apk
OUT="../TingXu-Lab-0.5.11-arm64.apk"
"$BT/apksigner" sign --ks "$HOME/.android/debug.keystore" --ks-key-alias androiddebugkey --ks-pass pass:android --out "$OUT" aligned.apk
"$BT/apksigner" verify --verbose "$OUT"
"$BT/aapt2" dump badging "$OUT" | head -20 || true
shasum -a256 "$OUT"
