plugins { id("com.google.devtools.ksp") }   // generates OutboxModule_Kest
description = "Kest transactional outbox: publish in the same transaction as your data, relay with retries and dead letters"
dependencies { api(project(":orm-sql")) }
