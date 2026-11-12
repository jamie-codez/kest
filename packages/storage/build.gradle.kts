plugins { id("com.google.devtools.ksp") }   // generates StorageModule_Kest
description = "Kest file storage: local disk, in-memory and S3-compatible drivers behind one StorageService"
dependencies { api(project(":core")) }
