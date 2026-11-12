# Performance

Speed is a non-negotiable for `http-server*` and `orm`. This document states what is built, what is *not yet known*, and how the claims will be earned.

## Rule: no number without a benchmark

Nothing in this repo has been benchmarked. "Fast" below means "designed to avoid known costs", not "measured".

## What the HTTP path already avoids

| Cost | Design |
|---|---|
| Reflection per request | None. Routes are generated lambdas; DI is generated at compile time |
| Route lookup | Segment trie: O(path segments), literal beats variable with backtracking, no regex |
| Header map copy | Netty adapter keeps header arrays and scans them; a map is built only if `headers` is read |
| Blocking I/O threads | Netty I/O threads only read/write; handlers run on virtual threads (default) |
| Buffer churn | Pooled direct buffers for responses; `Date` header formatted once per second |
| Unbounded memory | `HttpObjectAggregator` body limit (default 1 MiB), idle timeout, one in-flight request per connection |
| Syscall overhead | epoll/kqueue when the native jar is present; `FlushConsolidationHandler` |

## Known debts (will cost throughput until fixed)

- Request and response bodies are fully buffered. Fine for JSON APIs, wrong for large uploads and streaming (needs the streaming SPI).
- One in-flight request per connection (correct for ordering, but no HTTP/1.1 pipelining speedup). HTTP/2 not supported.
- Result is serialized to `ByteArray` and then copied into a Netty buffer; a direct-to-ByteBuf codec path would remove a copy.
- `HEAD` / `OPTIONS` are not handled.
- Validation and codecs have not been profiled.

## How it will be measured

1. `examples/bench`: the TechEmpower-style trio: **plaintext** (`GET /plaintext`), **json** (`GET /json`), **db** (single query + multiple queries, once `orm` exists).
2. Load tools: `wrk` for plaintext/json, `oha` or `k6` for latency percentiles, on a separate machine from the server.
3. Report: requests/s, p50/p99/p99.9 latency, RSS, startup time, with CPU count, JDK version, JVM flags.
4. Comparators with equivalent apps: Spring Boot (MVC with virtual threads, and WebFlux), Ktor (Netty), Micronaut. Same JSON library, same machine, same warm-up.
5. Connection scale test: 10k, 50k, 100k idle keep-alive connections; measure memory per connection.
6. Profile with JFR / async-profiler before every optimization. Optimize what the profile shows.

Results go in `docs/benchmarks/` with the exact commands, so anyone can reproduce or refute them.

## Targets worth aiming for (hypotheses, not claims)

- Startup under 100 ms for a small app on the JVM (no classpath scanning, no reflection proxies).
- Throughput in the same class as Netty-based Ktor/Vert.x on plaintext/json.
- Linear memory with connection count.
