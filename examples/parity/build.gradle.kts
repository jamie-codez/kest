// Tests for the NestJS-equivalent packages. Needs no database; Redis/NATS/RabbitMQ/Kafka/MQTT tests live in the microservices module.
plugins {
    kotlin("jvm")
    id("com.google.devtools.ksp")
}
kotlin { jvmToolchain(21) }
dependencies {
    implementation(project(":core"))
    implementation(project(":http-server"))
    implementation(project(":http-server-jdk"))
    implementation(project(":http-server-netty"))
    implementation(project(":json-jackson"))
    implementation(project(":validation"))
    implementation(project(":config"))
    implementation(project(":storage"))
    implementation(project(":security"))
    implementation(project(":throttler"))
    implementation(project(":cache"))
    implementation(project(":cache-redis"))
    implementation(project(":cache-caffeine"))
    implementation(project(":cache-memcached"))
    implementation(project(":throttler-redis"))
    implementation(project(":schedule"))
    implementation(project(":event-emitter"))
    implementation(project(":health"))
    implementation(project(":http-client"))
    implementation(project(":testing"))
    implementation(project(":orm"))
    implementation(project(":api-docs"))
    ksp(project(":processor"))
    kspTest(project(":processor"))
    testImplementation(kotlin("test"))
    testImplementation("org.bouncycastle:bcprov-jdk18on:1.78.1")   // bcrypt and argon2id password hashing
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.3")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
tasks.test { useJUnitPlatform() }
