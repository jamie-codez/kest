plugins { application }
description = "The kest command line tool: kest new, kest generate (module, controller, service, guard, resource, library...) and project helpers. Also runs as a Gradle task."
application {
    mainClass.set("io.kest.cli.MainKt")
    applicationName = "kest"
}
dependencies {
    testImplementation(kotlin("test"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.3")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
tasks.test { useJUnitPlatform() }
// `kest new` starts a project on the release this tool belongs to
tasks.jar { manifest { attributes("Implementation-Version" to project.version.toString()) } }
