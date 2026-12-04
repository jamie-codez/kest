// A backend written in Scala on Kest. No processor: Kest reads the annotations at start-up (the `reflect` package).
plugins { scala }
java { toolchain { languageVersion.set(JavaLanguageVersion.of(11)) } }
dependencies {
    implementation("org.scala-lang:scala-library:2.13.16")
    implementation("com.fasterxml.jackson.module:jackson-module-scala_2.13:2.18.2")
    implementation(project(":core"))
    implementation(project(":http-server"))
    implementation(project(":http-server-jdk"))
    implementation(project(":json-jackson"))
    implementation(project(":validation"))
    implementation(project(":reflect"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.3")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
tasks.test { useJUnitPlatform() }
