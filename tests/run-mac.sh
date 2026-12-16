#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
export JAVA_HOME="$(/usr/libexec/java_home -v 21)"
export PATH="$JAVA_HOME/bin:$PATH"
B="$(mktemp -d)"
trap 'rm -rf "$B"' EXIT
bash build-mac.sh
clang++ -std=c++17 -O1 -Wall -Wextra -Ivendor/include -Iengine tests/logic.cpp -o "$B/check"
"$B/check"
clang++ -std=c++17 -O2 -dynamiclib -Ivendor/include -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/darwin" engine/{inference,jni}.cpp -Lvendor/mac -lsherpa-onnx-c-api -Wl,-rpath,"$PWD/vendor/mac" -o "$B/libtingxu.dylib"
CP="build/android/app.jar:$HOME/gradle-8.9/lib/kotlin-stdlib-1.9.23.jar"
javac -cp "$CP" -d "$B" tests/BridgeTest.java
ffmpeg -v error -i tests/zh.wav -ar 48000 -ac 1 -f s16le "$B/48.pcm"
java -Xcheck:jni -Djava.library.path="$B" -cp "$B:$CP" BridgeTest "$B/48.pcm" "$B/16.pcm"
python3 tests/regression.py
