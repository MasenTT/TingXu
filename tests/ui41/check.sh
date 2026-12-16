#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/../.."
export JAVA_HOME="$(/usr/libexec/java_home -v 21)"
export PATH="$JAVA_HOME/bin:$PATH"
K="$HOME/gradle-8.9/lib"
T=$(mktemp -d)
trap 'rm -rf "$T"' EXIT
java -cp "$K/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -jvm-target 17 -cp "build/android/app.jar:$K/kotlin-stdlib-1.9.23.jar" tests/ui41/FlowTest.kt -d "$T/ui.jar"
java -cp "$T/ui.jar:build/android/app.jar:$K/kotlin-stdlib-1.9.23.jar" cn.tingxu.lab.FlowTest
bash tests/mi14_v6/catalog.sh
