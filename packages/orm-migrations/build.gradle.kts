plugins { id("com.google.devtools.ksp") }   // generates the mapper for the migrations table
description = "Kest ORM migrations: versioned SQL or code migrations with checksums, a history table, and a lock so several instances can start together"
dependencies { api(project(":orm-sql")) }
