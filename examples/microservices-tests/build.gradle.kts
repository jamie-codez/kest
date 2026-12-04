// Runs the same microservice contract over every transport against real servers (tools/test-infra.sh up brokers).
plugins {
    kotlin("jvm")
    id("com.google.devtools.ksp")
}
kotlin { jvmToolchain(11) }
dependencies {
    implementation(project(":core"))
    implementation(project(":http-server"))
    implementation(project(":json-jackson"))
    implementation(project(":validation"))
    implementation(project(":microservices"))
    implementation(project(":microservices-redis"))
    implementation(project(":microservices-nats"))
    implementation(project(":microservices-mqtt"))
    implementation(project(":microservices-rabbitmq"))
    implementation(project(":microservices-kafka"))
    implementation(project(":microservices-grpc"))
    implementation(project(":grpc-docs"))
    implementation(project(":http-server-netty"))
    ksp(project(":processor"))
    kspTest(project(":processor"))
    testImplementation(project(":testing"))
    testImplementation(kotlin("test"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.3")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
tasks.test { useJUnitPlatform(); testLogging { showStandardStreams = false } }
