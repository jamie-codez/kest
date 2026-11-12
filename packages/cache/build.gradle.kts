plugins { id("com.google.devtools.ksp") }   // generates CacheModule_Kest
description = "Kest cache (NestJS cache-manager): CacheService, pluggable stores, TTL, CacheInterceptor with @CacheTtl / @CacheKey"
dependencies { api(project(":http-server")) }
