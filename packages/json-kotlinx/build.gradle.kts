plugins { id("com.google.devtools.ksp") }
description = "Kest JSON codec backed by kotlinx.serialization"
dependencies {
    api(project(":http-server"))
    api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
}
