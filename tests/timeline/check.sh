#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/../.."
export JAVA_HOME="$(/usr/libexec/java_home -v 21)"
K="$HOME/gradle-8.9/lib"
T=$(mktemp -d)
trap 'rm -rf "$T"' EXIT
"$JAVA_HOME/bin/java" -cp "$K/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -jvm-target 17 -cp "$K/kotlin-stdlib-1.9.23.jar" mobile/src/cn/tingxu/lab/CustomerTimeline.kt tests/timeline/TimelineTest.kt -d "$T/out.jar"
"$JAVA_HOME/bin/java" -cp "$T/out.jar:$K/kotlin-stdlib-1.9.23.jar" cn.tingxu.lab.TimelineTest
