#!/usr/bin/env bash
# Offline verification (no Gradle, no network): compiles the packages with the Kotlin compiler bundled in
# Gradle, using hand-written copies of the processor's output (verify/generated), then runs the checks.
# NOT exercised here: the KSP processor itself, the Jackson package, real kotlinx serialization, Gradle wiring.
set -euo pipefail
G=${GRADLE_LIB:-/opt/gradle-8.14.3/lib}
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
P="$ROOT/packages"
OUT="$ROOT/verify/out"; rm -rf "$OUT"; mkdir -p "$OUT"
KCP="$G/kotlin-compiler-embeddable-2.0.21.jar:$G/kotlin-stdlib-2.0.21.jar:$G/kotlin-script-runtime-2.0.21.jar:$G/kotlin-reflect-2.0.21.jar:$G/trove4j-1.0.20200330.jar:$G/annotations-24.0.1.jar:$G/kotlinx-coroutines-core-jvm-1.6.4.jar"
STD="$G/kotlin-stdlib-2.0.21.jar"
SER="$G/kotlinx-serialization-core-jvm-1.6.2.jar:$G/kotlinx-serialization-json-jvm-1.6.2.jar"
kc() { java -cp "$KCP" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -jvm-target 21 -nowarn "$@" 2>&1 | grep -v JAVA_TOOL_OPTIONS || true; }
GEN="$ROOT/verify/generated"
kc -cp "$STD" -d "$OUT/core" "$P/core/src/main/kotlin"
kc -cp "$STD:$OUT/core" -d "$OUT/http" "$P/http-server/src/main/kotlin"
kc -cp "$STD:$OUT/core:$OUT/http" -d "$OUT/jdk" "$P/http-server-jdk/src/main/kotlin"
kc -cp "$STD:$OUT/core:$OUT/http:$SER" -d "$OUT/kotlinx" "$P/json-kotlinx/src/main/kotlin" "$GEN/KotlinxJsonModule_Kest.kt"
kc -cp "$STD:$OUT/core:$OUT/http" -d "$OUT/validation" "$P/validation/src/main/kotlin" "$GEN/ValidationModule_Kest.kt"
LIBS="$STD:$OUT/core:$OUT/http:$OUT/jdk:$OUT/kotlinx:$OUT/validation:$SER"
kc -cp "$LIBS" -d "$OUT/app" "$ROOT/examples/basic/src/main/kotlin" "$GEN/AuthModule_Kest.kt" "$GEN/UsersModule_Kest.kt" "$GEN/AppModule_Kest.kt" "$GEN/CreateUserDto_Validator.kt"
RT="$LIBS:$OUT/app"
kc -cp "$RT" -d "$OUT/c1" "$ROOT/verify/Checks.kt"
kc -cp "$RT" -d "$OUT/c2" "$ROOT/verify/HttpChecks.kt"
kc -cp "$RT" -d "$OUT/c3" "$ROOT/verify/ValidationChecks.kt"
echo "== runtime checks";    java -cp "$RT:$OUT/c1" ChecksKt 2>&1 | grep -v JAVA_TOOL_OPTIONS
echo "== http checks";       java -cp "$RT:$OUT/c2" HttpChecksKt 2>&1 | grep -v -E "JAVA_TOOL_OPTIONS|^\s+at |^\[kest\] (mapped|listening)|^java.lang.IllegalState"
echo "== validation checks"; java -cp "$RT:$OUT/c3" ValidationChecksKt 2>&1 | grep -v JAVA_TOOL_OPTIONS
