plugins { id("com.google.devtools.ksp") }
description = "Kest JSON codec backed by Jackson"
dependencies {
    api(project(":http-server"))
    api("com.fasterxml.jackson.module:jackson-module-kotlin:2.18.2")
    api("com.fasterxml.jackson.datatype:jackson-datatype-jsr310:2.18.2")
}
