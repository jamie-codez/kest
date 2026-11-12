plugins { id("com.google.devtools.ksp") }   // generates HttpClientModule_Kest
description = "Kest HTTP client (NestJS HttpModule / axios): base URL, timeouts, default headers, retries with backoff, interceptors, JSON bodies"
dependencies { api(project(":http-server")) }
