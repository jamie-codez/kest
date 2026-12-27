// A microservice system: an orders service publishes events over NATS, and a notifications service (several instances) stores them
// in PostgreSQL and streams them to browsers as server-sent events, to every subscriber of a topic or to one targeted user.
plugins {
    kotlin("jvm")
    id("com.google.devtools.ksp")
    application
}
kotlin { jvmToolchain(11) }
dependencies {
    implementation(project(":core"))
    implementation(project(":http-server"))
    implementation(project(":http-server-netty"))
    implementation(project(":json-jackson"))
    implementation(project(":orm"))
    implementation(project(":orm-postgres"))
    implementation(project(":microservices"))
    implementation(project(":microservices-nats"))
    ksp(project(":processor"))
    kspTest(project(":processor"))
    testImplementation(kotlin("test"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.3")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
tasks.test { useJUnitPlatform() }
application { mainClass.set("notify.MainKt") }
