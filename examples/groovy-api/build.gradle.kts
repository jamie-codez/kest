// A backend written in Groovy on Kest, wired by the `reflect` package at start-up.
plugins { groovy }
java { toolchain { languageVersion.set(JavaLanguageVersion.of(11)) } }
dependencies {
    implementation("org.apache.groovy:groovy:4.0.24")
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
