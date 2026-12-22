plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")      // DTOs use @Serializable (kotlinx codec). Swap the codec package to use Jackson.
    id("com.google.devtools.ksp")
    application
}
kotlin { jvmToolchain(11) }
dependencies {
    // Inside this repo we use project dependencies. In your own app it is:
    //   implementation(platform("com.github.jamie-codez.kest:bom:v2.2.0"))   // JitPack; see getting-started/gradle
    //   implementation("com.github.jamie-codez.kest:core")
    //   implementation("com.github.jamie-codez.kest:http-server-jdk")   // or http-server-netty for production load
    //   implementation("com.github.jamie-codez.kest:json-kotlinx")
    //   implementation("com.github.jamie-codez.kest:validation")
    //   ksp("com.github.jamie-codez.kest:processor")
    implementation(project(":core"))
    implementation(project(":http-server"))
    implementation(project(":http-server-jdk"))
    implementation(project(":json-kotlinx"))
    implementation(project(":validation"))
    ksp(project(":processor"))
}
application { mainClass.set("example.MainKt") }

