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
UI=mobile/src/cn/tingxu/lab/MainActivity.kt
AFTER_SCAN="$(sed -n '/private fun scanFromTasks()/,/private fun headerView()/p' "$UI")"
grep -Fq 'manualScanResult=needsSource to message' <<< "$AFTER_SCAN"
if grep -Eq 'AlertDialog|[.]show[(]' <<< "$AFTER_SCAN"; then echo "Manual scan callback opened a dialog"; exit 1;fi
grep -Fq '正在保存分享的录音' "$UI"
grep -Fq '副本已保存，正在加入转写队列' "$UI"
echo "PASS manual scan uses inline results only; share copy and persisted queue steps have separate notices (source guard)"
