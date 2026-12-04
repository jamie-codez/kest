// A backend written entirely in Java on Kest. Kotlin is only the build tool's helper (KSP runs the Kest processor over the Java sources).
plugins {
    kotlin("jvm")
    id("com.google.devtools.ksp")
    application
}
// The example is written with records and Stream.toList(), which need Java 16 or later, so it compiles for 17.
// Kest itself still runs on 11; this example's tests run on the matrix version, but never below 17.
kotlin { jvmToolchain(17) }
java { toolchain { languageVersion.set(JavaLanguageVersion.of(17)) } }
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
tasks.test {
    useJUnitPlatform()
    val requested = (findProperty("kest.testJava") as String?)?.toInt() ?: 11
    javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(maxOf(17, requested))) })
}
application { mainClass.set("jdemo.Application") }
