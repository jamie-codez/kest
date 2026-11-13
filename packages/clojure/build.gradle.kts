description = "Kest for Clojure: a small kest.core namespace to describe a module, its providers and routes as plain data and functions"
dependencies {
    api(project(":reflect"))
    api("org.clojure:clojure:1.12.0")
    testImplementation(project(":http-server-jdk"))
    testImplementation(project(":json-jackson"))
    testImplementation(kotlin("test"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.3")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
tasks.test { useJUnitPlatform() }
