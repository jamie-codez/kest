description = "Kest Maven plugin: runs the Kest processor (through KSP) during a Maven build, so Kotlin and Java projects build without Gradle"
dependencies {
    compileOnly("org.apache.maven:maven-plugin-api:3.9.9")
    compileOnly("org.apache.maven:maven-core:3.9.9")
    implementation(project(":processor"))
    implementation("com.google.devtools.ksp:symbol-processing-api:2.3.13")
    implementation("com.google.devtools.ksp:symbol-processing-common-deps:2.3.13")
    implementation("com.google.devtools.ksp:symbol-processing-aa-embeddable:2.3.13")
}

// the plugin descriptor carries the plugin's own version, so Maven can match it to the artifact
tasks.processResources {
    inputs.property("version", project.version.toString())
    filesMatching("META-INF/maven/plugin.xml") { filter { it.replace("@VERSION@", project.version.toString()) } }
}
