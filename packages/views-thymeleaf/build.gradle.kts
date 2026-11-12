description = "Kest views: Thymeleaf as the template engine for @Render and mail"
dependencies {
    api(project(":template"))
    api("org.thymeleaf:thymeleaf:3.1.2.RELEASE")
    runtimeOnly("org.slf4j:slf4j-simple:2.0.16")
}
