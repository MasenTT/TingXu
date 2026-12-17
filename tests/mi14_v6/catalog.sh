#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/../.."
export JAVA_HOME="$(/usr/libexec/java_home -v 21)"
export PATH="$JAVA_HOME/bin:$PATH"
K="$HOME/gradle-8.9/lib"
T=$(mktemp -d)
trap 'rm -rf "$T"' EXIT
java -cp "$K/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -jvm-target 17 -cp "$K/kotlin-stdlib-1.9.23.jar" mobile/src/cn/tingxu/lab/Catalog.kt mobile/src/cn/tingxu/lab/Background.kt mobile/src/cn/tingxu/lab/ContinuousScan.kt mobile/src/cn/tingxu/lab/PeriodicPlan.kt mobile/src/cn/tingxu/lab/SharedRecordings.kt tests/mi14_v6/CatalogTest.kt tests/mi14_v6/Scale.kt tests/mi14_v6/SharedRecordingsTest.kt tests/mi14_v6/BackgroundRecoveryTest.kt tests/mi14_v6/ForegroundMicReceiptTest.kt tests/mi14_v6/PeriodicPlanTest.kt tests/mi14_v6/ContinuousScanTest.kt -d "$T/queue.jar"
java -cp "$T/queue.jar:$K/kotlin-stdlib-1.9.23.jar" cn.tingxu.lab.CatalogTest
java -cp "$T/queue.jar:$K/kotlin-stdlib-1.9.23.jar" cn.tingxu.lab.Scale
java -cp "$T/queue.jar:$K/kotlin-stdlib-1.9.23.jar" cn.tingxu.lab.SharedRecordingsTest
java -cp "$T/queue.jar:$K/kotlin-stdlib-1.9.23.jar" cn.tingxu.lab.BackgroundRecoveryTest
java -cp "$T/queue.jar:$K/kotlin-stdlib-1.9.23.jar" cn.tingxu.lab.ForegroundMicReceiptTest
java -cp "$T/queue.jar:$K/kotlin-stdlib-1.9.23.jar" cn.tingxu.lab.PeriodicPlanTest
java -cp "$T/queue.jar:$K/kotlin-stdlib-1.9.23.jar" cn.tingxu.lab.ContinuousScanTest
