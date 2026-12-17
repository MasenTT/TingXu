#!/bin/bash
set -eu
cd "$(dirname "$0")/../.."
export JAVA_HOME="$(/usr/libexec/java_home -v 21)"
export PATH="$JAVA_HOME/bin:$PATH"
K="$HOME/gradle-8.9/lib"
mkdir -p build/qa511
java -cp "$K/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -jvm-target 17 -cp "$K/kotlin-stdlib-1.9.23.jar" mobile/src/cn/tingxu/lab/ReaderGuide.kt tests/review511/ReaderTest.kt -d build/qa511/reader.jar
java -cp "build/qa511/reader.jar:$K/kotlin-stdlib-1.9.23.jar" cn.tingxu.lab.ReaderTest
