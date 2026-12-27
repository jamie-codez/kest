description = "Kest for Scala, Groovy and any JVM language: reads @Module, @Controller and the other annotations by reflection at start-up, instead of a build-time processor"
dependencies {
    api(project(":http-server"))
    api(project(":validation"))
    compileOnly(project(":config"))      // @Value is read only when the application has the config package
    testImplementation(project(":config"))
    implementation("org.jetbrains.kotlin:kotlin-reflect:2.3.21")
    testImplementation(project(":http-server-jdk"))
    testImplementation(project(":json-jackson"))
    testImplementation(project(":json-kotlinx"))
    testImplementation(kotlin("test"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.3")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test { useJUnitPlatform() }
