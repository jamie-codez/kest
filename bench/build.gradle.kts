// Benchmarks: HTTP engines (Kest vs hand-written baselines) and the ORM (Kest repositories vs hand-written JDBC).
// Run with bench/scripts/run-http.sh and bench/scripts/run-orm.sh; results are written up in docs/benchmarks.md.
plugins {
    kotlin("jvm")
    id("com.google.devtools.ksp")
    application
}
kotlin { jvmToolchain(21) }
dependencies {
    implementation(project(":core"))
    implementation(project(":http-server"))
    implementation(project(":http-server-netty"))
    implementation(project(":http-server-jdk"))
    implementation(project(":json-jackson"))
    implementation(project(":orm"))
    implementation(project(":orm-postgres"))
    ksp(project(":processor"))
}
application { mainClass.set("bench.ServerMainKt") }
tasks.register<JavaExec>("loadgen") { classpath = sourceSets["main"].runtimeClasspath; mainClass.set("bench.LoadGenKt") }
tasks.register<JavaExec>("ormbench") { classpath = sourceSets["main"].runtimeClasspath; mainClass.set("bench.OrmBenchKt") }
