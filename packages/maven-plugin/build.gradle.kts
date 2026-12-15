description = "Kest Maven plugin: runs the Kest processor (through KSP) during a Maven build, so Kotlin and Java projects build without Gradle"
dependencies {
    compileOnly("org.apache.maven:maven-plugin-api:3.9.9")
    compileOnly("org.apache.maven:maven-core:3.9.9")
    implementation(project(":processor"))
    implementation("com.google.devtools.ksp:symbol-processing-api:2.3.13")
    implementation("com.google.devtools.ksp:symbol-processing-common-deps:2.3.13")
    implementation("com.google.devtools.ksp:symbol-processing-aa-embeddable:2.3.13")

    testImplementation(kotlin("test"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.3")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
tasks.test { useJUnitPlatform() }

// the plugin descriptor carries the plugin's own group and version, so Maven can match them to the artifact it resolved
tasks.processResources {
    inputs.property("version", project.version.toString())
    inputs.property("group", project.group.toString())
    filesMatching("META-INF/maven/plugin.xml") {
        filter { it.replace("@VERSION@", project.version.toString()).replace("@GROUP@", project.group.toString()) }
    }
}
