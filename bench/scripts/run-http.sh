#!/usr/bin/env bash
# HTTP benchmark: each engine in its own JVM, driven by the load generator in another. Usage: bench/scripts/run-http.sh [connections] [warmup s] [measure s]
set -euo pipefail
cd "$(dirname "$0")/../.."
JAVA="${JAVA_HOME:?set JAVA_HOME to a JDK 21}/bin/java"
CONNS="${1:-64}"; WARM="${2:-4}"; MEASURE="${3:-10}"; PORT=18090
./gradlew -q :bench:installDist
CP="bench/build/install/bench/lib/*"
run() { # engine method path [body]
  local engine=$1 method=$2 path=$3 body=${4:-}
  "$JAVA" -Xms512m -Xmx512m -cp "$CP" bench.ServerMainKt "$engine" $PORT > /tmp/bench-server.log 2>&1 &
  local pid=$!
  until grep -q READY /tmp/bench-server.log 2>/dev/null; do sleep 0.3; done
  # a short warm-up so the JIT has compiled the hot path before the clock starts is part of LoadGen's warm-up
  local out; out=$(SERVER_PID=$pid "$JAVA" -cp "$CP" bench.LoadGenKt $PORT "$method" "$path" "$CONNS" "$WARM" "$MEASURE" $body)
  kill $pid 2>/dev/null || true; wait $pid 2>/dev/null || true
  printf "%-18s %-6s %-12s %s\n" "$engine" "$method" "$path" "$out"
}
echo "connections=$CONNS warmup=${WARM}s measure=${MEASURE}s"
for e in raw-netty kest-netty-loop kest-netty raw-jdk kest-jdk; do
  for p in /plaintext /json /param/42; do run $e GET $p; done
done
for e in kest-netty-loop kest-netty kest-jdk; do run $e POST /echo '{"id":7,"name":"widget","tags":["a","b","c"]}'; done
