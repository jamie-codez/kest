plugins { id("com.google.devtools.ksp") }   // generates ViewsModule_Kest
description = "Kest views (NestJS MVC): @Render and View responses, backed by any template engine (built-in Mustache; FreeMarker and Thymeleaf in views-freemarker / views-thymeleaf)"
dependencies {
    api(project(":http-server"))
    api(project(":template"))
}
