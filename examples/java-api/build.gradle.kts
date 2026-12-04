// A backend written entirely in Java on Kest. Kotlin is only the build tool's helper (KSP runs the Kest processor over the Java sources).
plugins {
    kotlin("jvm")
    id("com.google.devtools.ksp")
    application
}
kotlin { jvmToolchain(11) }
java { toolchain { languageVersion.set(JavaLanguageVersion.of(21)) } }
dependencies {
    implementation(project(":core"))
    implementation(project(":http-server"))
    implementation(project(":http-server-netty"))
    testImplementation(project(":http-server-jdk"))
    implementation(project(":json-jackson"))
    implementation(project(":validation"))
    implementation(project(":api-docs"))
    implementation(project(":orm"))
    implementation(project(":orm-postgres"))
    ksp(project(":processor"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.3")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
tasks.test { useJUnitPlatform() }
application { mainClass.set("jdemo.Application") }
