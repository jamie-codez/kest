#!/usr/bin/env bash
# Dispatch cost: the same endpoints on the I/O thread (@NonBlocking), on virtual threads (default), and a handler that really blocks.
# Usage: bench/scripts/run-dispatch.sh [connections] [warmup s] [measure s]
set -euo pipefail
cd "$(dirname "$0")/../.."
JAVA="${JAVA_HOME:?set JAVA_HOME to a JDK 21}/bin/java"
CONNS="${1:-64}"; WARM="${2:-5}"; MEASURE="${3:-10}"; PORT=18090
./gradlew -q :bench:installDist
CP="bench/build/install/bench/lib/*"
run() { local engine=$1 method=$2 path=$3 body=${4:-}
  "$JAVA" -Xms512m -Xmx512m -cp "$CP" bench.ServerMainKt "$engine" $PORT > /tmp/bench-server.log 2>&1 &
  local pid=$!
  until grep -q READY /tmp/bench-server.log 2>/dev/null; do sleep 0.3; done
  local out; out=$(SERVER_PID=$pid "$JAVA" -cp "$CP" bench.LoadGenKt $PORT "$method" "$path" "$CONNS" "$WARM" "$MEASURE" $body)
  kill $pid 2>/dev/null || true; wait $pid 2>/dev/null || true
  printf "%-18s %-6s %-14s %s\n" "$engine" "$method" "$path" "$out"; }
echo "connections=$CONNS warmup=${WARM}s measure=${MEASURE}s"
for p in /plaintext /json /param/42; do run raw-netty GET $p; done
for p in /plaintext /json /param/42; do run kest-netty-loop GET $p; done
for p in /plaintext /json /param/42; do run kest-netty GET $p; done            # default: virtual threads
for p in /nb/plaintext /nb/json /nb/param/42; do run kest-netty GET $p; done   # default engine, @NonBlocking route
run kest-netty POST /echo '{"id":7,"name":"widget","tags":["a","b","c"]}'
run kest-netty POST /nb/echo '{"id":7,"name":"widget","tags":["a","b","c"]}'
run kest-netty GET /sleep                                                       # blocks 2 ms: virtual threads overlap the waits
run kest-netty-loop GET /sleep                                                  # same handler on the I/O threads: they stall
