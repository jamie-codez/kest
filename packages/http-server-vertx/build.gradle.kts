plugins { id("com.google.devtools.ksp") }   // generates the module descriptors the adapter tests use
description = "Kest HTTP server engine on Eclipse Vert.x (event loops, non-blocking I/O). Plug it in wherever NettyHttpAdapter or JdkHttpAdapter goes."
dependencies {
    api(project(":http-server"))
    api("io.vertx:vertx-core:5.2.3")
}
dependencies {
    testImplementation(project(":testing"))
    testImplementation(project(":json-jackson"))
}
