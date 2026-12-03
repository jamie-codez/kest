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
    implementation(project(":json-jackson"))
    implementation(project(":validation"))
    implementation(project(":api-docs"))
    implementation(project(":orm"))
    implementation(project(":orm-postgres"))     // pick the databases you use by depending on their plugin
    implementation(project(":orm-mysql"))
    implementation(project(":orm-mongo"))
    implementation(project(":orm-migrations"))
    implementation(project(":health-orm"))
    implementation(project(":config"))
    implementation(project(":outbox"))
    implementation(project(":workflow"))
    ksp(project(":processor"))
    kspTest(project(":processor"))
    testImplementation(project(":http-server-jdk"))
    testImplementation(project(":cache-caffeine"))   // query-cache providers exercised by QueryCacheTest
    testImplementation(project(":cache-redis"))
    testImplementation(kotlin("test"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.3")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
tasks.test { useJUnitPlatform() }
application { mainClass.set("store.MainKt") }
