plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")      // DTOs use @Serializable (kotlinx codec). Swap the codec package to use Jackson.
    id("com.google.devtools.ksp")
    application
}
kotlin { jvmToolchain(11) }
dependencies {
    // Inside this repo we use project dependencies. In your own app it is:
    //   implementation(platform("io.kest.framework:bom:<version>"))
    //   implementation("io.kest.framework:core")
    //   implementation("io.kest.framework:http-server-jdk")   // or http-server-netty for production load
    //   implementation("io.kest.framework:json-kotlinx")
    //   implementation("io.kest.framework:validation")
    //   ksp("io.kest.framework:processor")
    implementation(project(":core"))
    implementation(project(":http-server"))
    implementation(project(":http-server-jdk"))
    implementation(project(":json-kotlinx"))
    implementation(project(":validation"))
    ksp(project(":processor"))
}
application { mainClass.set("example.MainKt") }

