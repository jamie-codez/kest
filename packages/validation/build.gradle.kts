plugins { id("com.google.devtools.ksp") }   // generates ValidationModule_Kest
description = "Kest validation: class-validator style annotations, generated validators, ValidationPipe"
dependencies { api(project(":http-server")) }
