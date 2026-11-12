plugins { id("com.google.devtools.ksp") }   // generates WorkflowModule_Kest
description = "Kest durable workflows: steps, sleeps and retries that survive restarts"
dependencies { api(project(":orm-sql")) }
