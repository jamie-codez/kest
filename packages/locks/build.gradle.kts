plugins { id("com.google.devtools.ksp") }   // generates LocksModule_Kest
description = "Kest distributed locks: LockService, @Locked, in-memory store"
dependencies { api(project(":core")) }
