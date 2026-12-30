#!/usr/bin/env bash
# Builds and runs the JVM tests without Gradle. Usage: test.sh [TestClass...] (all by default).
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
KL="${KOTLIN_LIB:-/opt/gradle-8.14.3/lib}"
CO="${COROUTINES_JAR:-$KL/kotlinx-coroutines-core-jvm-1.6.4.jar}"
ANDROID_JAR="${ANDROID_JAR:-/home/claude/tc/android35.jar}"
OUT="${TEST_OUT:-/tmp/ojos-test}"
CP=$(ls $KL/kotlin-compiler-embeddable-*.jar $KL/kotlin-stdlib-[0-9]*.jar $KL/kotlin-script-runtime-*.jar $KL/kotlin-reflect-*.jar $KL/kotlin-daemon-embeddable-*.jar $KL/trove4j-*.jar $KL/annotations-*.jar | tr '\n' ':')$CO
STD=$(ls $KL/kotlin-stdlib-[0-9]*.jar | head -1)
JU=$KL/junit-4.13.2.jar:$KL/hamcrest-core-1.3.jar
rm -rf "$OUT" && mkdir -p "$OUT"
# Only the code that does not depend on Android (domain, application and protocol) plus the tests
SRC="$ROOT/app/src/main/java/io/github/mariogarcia79/oledlink"
FILES=$(find "$SRC/domain" "$SRC/application" "$SRC/adapter/outbound/protocol" "$SRC/adapter/outbound/cloud/HttpCloudApi.kt" "$SRC/adapter/outbound/ble/LegacyDfu.kt" "$SRC/adapter/outbound/media/gif" -name "*.kt" 2>/dev/null || true)
java -cp "$CP" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -cp "$STD:$CO:$JU" -d "$OUT" -jvm-target 1.8 -no-stdlib -no-reflect \
  $FILES "$ROOT/app/src/test/java" 2>&1 | grep -v "^warning\|Picked up" || true
cp -r "$ROOT/app/src/test/resources/." "$OUT/" 2>/dev/null || true
# Vectors shared with the server and the test server (CloudEndToEndTest: needs node and server/dist)
cp -r "$ROOT/../test-vectors" "$OUT/test-vectors"
export OJOS_E2E="${OJOS_E2E:-$ROOT/../tools/e2e/server.js}"
if [ $# -eq 0 ]; then
  set -- $(cd "$OUT" && find . -name '*Test.class' | sed 's|^\./||; s|\.class$||; s|/|.|g' | grep -v '\$')
fi
java -cp "$OUT:$STD:$CO:$JU" org.junit.runner.JUnitCore "$@"
