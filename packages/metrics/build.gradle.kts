plugins { id("com.google.devtools.ksp") }   // generates MetricsModule_Kest
description = "Kest metrics: counters, gauges and histograms in a thread-safe registry, JVM and HTTP metrics, a Prometheus /metrics endpoint, and @Timed / @Counted method decorators"
dependencies { api(project(":http-server")) }
