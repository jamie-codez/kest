plugins {
    `java-platform`
    `maven-publish`
}

description = "Kest Bill of Materials: import once, then add packages without versions."

// Every package under packages/ is constrained to this release's version automatically.
dependencies {
    constraints {
        rootProject.file("packages").listFiles { f -> f.isDirectory && File(f, "build.gradle.kts").exists() }!!
            .sortedBy { it.name }
            .forEach { api("${project.group}:${it.name}:${project.version}") }
    }
}

publishing {
    publications { create<MavenPublication>("bom") { from(components["javaPlatform"]) } }
}
