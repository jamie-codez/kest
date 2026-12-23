// The NestJS tutorials, built with Kest: one package per tutorial under src/main, each with a test that runs it over real HTTP or real brokers.
plugins {
    kotlin("jvm")
    id("com.google.devtools.ksp")
}
kotlin { jvmToolchain(11) }   // Java 11 bytecode like the rest of Kest, so the tests run on every JDK in the CI matrix
dependencies {
    implementation(project(":core"))
    implementation(project(":http-server"))
    implementation(project(":json-jackson"))
    implementation(project(":validation"))
    implementation(project(":security"))
    implementation(project(":config"))
    implementation(project(":ktorm"))
    implementation(project(":orm"))
    implementation(project(":orm-mongo"))
    implementation(project(":graphql"))
    runtimeOnly("com.h2database:h2:2.4.240")   // the tutorials run on in-memory H2 unless a URL says otherwise
    implementation(project(":microservices"))
    implementation(project(":queue"))
    implementation(project(":schedule"))
    implementation(project(":storage"))
    implementation(project(":webhooks"))
    implementation(project(":ai"))
    implementation(project(":mcp"))
    implementation(project(":microservices-rabbitmq"))
    implementation(project(":microservices-redis"))
    implementation(project(":orm-postgres"))     // the databases tutorial configures Postgres, MySQL and MongoDB
    implementation(project(":orm-mysql"))
    implementation(project(":queue-redis"))
    implementation(project(":mailer"))
    implementation(project(":http-client"))
    implementation(project(":event-emitter"))
    implementation(project(":websocket"))
    implementation(project(":http-server-netty"))
    ksp(project(":processor"))
    kspTest(project(":processor"))
    testImplementation(project(":http-server-jdk"))
    testImplementation(kotlin("test"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.3")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
tasks.test { useJUnitPlatform() }
