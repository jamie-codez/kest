plugins { id("com.google.devtools.ksp") }   // generates ThrottlerModule_Kest
description = "Kest throttler (NestJS @nestjs/throttler): rate limiting guard, @Throttle / @SkipThrottle, pluggable storage"
dependencies { api(project(":http-server")) }
