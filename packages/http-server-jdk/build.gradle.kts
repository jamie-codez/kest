plugins { id("com.google.devtools.ksp") }   // generates the module descriptors the adapter tests use
description = "Kest HTTP server engine on the JDK built-in server (virtual threads, zero dependencies). For tests and small services; use http-server-netty for load."
dependencies { api(project(":http-server")) }
dependencies { testImplementation(project(":testing")) }
