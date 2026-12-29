// WebSockets, queues, CQRS, sessions/CSRF/static files, mail and GraphQL, tested against the real engines and servers.
plugins {
    kotlin("jvm")
    id("com.google.devtools.ksp")
}
kotlin { jvmToolchain(11) }
dependencies {
    implementation(project(":core"))
    implementation(project(":http-server"))
    implementation(project(":http-server-netty"))
    implementation(project(":http-server-jdk"))
    implementation(project(":http-server-vertx"))
    implementation(project(":json-jackson"))
    implementation(project(":websocket"))
    implementation(project(":queue"))
    implementation(project(":queue-redis"))
    implementation(project(":config"))
    implementation(project(":session-redis"))
    implementation(project(":cqrs"))
    implementation(project(":mailer"))
    implementation(project(":metrics"))
    implementation(project(":opentelemetry"))
    implementation(project(":http-client"))
    testImplementation("io.opentelemetry:opentelemetry-sdk-testing:1.44.1")
    implementation(project(":views"))
    implementation(project(":views-freemarker"))
    implementation(project(":views-thymeleaf"))
    implementation(project(":graphql"))
    implementation(project(":rpc"))
    implementation(project(":resilience"))
    implementation(project(":idempotency"))
    implementation(project(":locks"))
    implementation(project(":locks-redis"))
    implementation(project(":i18n"))
    implementation(project(":security"))
    implementation(project(":sentry"))
    implementation(project(":commander"))
    implementation(project(":storage"))
    implementation(project(":ai"))
    implementation(project(":api-docs"))
    implementation(project(":serverless"))
    implementation(project(":webhooks"))
    implementation(project(":websocket-redis"))
    implementation(project(":lgtm"))
    implementation(project(":mcp"))
    implementation(project(":testing"))
    ksp(project(":processor"))
    kspTest(project(":processor"))
    testImplementation(kotlin("test"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.3")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
// A shutdown test starts a child JVM on Java 21, whatever the tests themselves run on: the virtual-thread case needs it (see GracefulShutdownTest).
val java21Launcher = javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) }
tasks.test {
    useJUnitPlatform()
    // Resolved when the task runs, not at configuration: the toolchain is only needed by this task.
    doFirst { systemProperty("kest.test.java21", java21Launcher.get().executablePath.asFile.absolutePath) }
}
