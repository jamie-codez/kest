plugins { id("com.google.devtools.ksp") }   // generates HealthModule_Kest
description = "Kest health (NestJS Terminus): health indicators (memory, disk, HTTP, any check) and a /health endpoint with 503 on failure"
dependencies { api(project(":http-server")) }
