plugins { id("com.google.devtools.ksp") }   // generates the module descriptors the adapter tests use
description = "Kest HTTP server engine on Netty 4.2: epoll/kqueue/nio, pooled direct buffers, virtual-thread or event-loop dispatch, TLS, graceful shutdown"

val netty = "4.2.0.Final"
dependencies {
    api(project(":http-server"))
    api("io.netty:netty-codec-http:$netty")
    api("io.netty:netty-codec-http2:$netty")
    api("io.netty:netty-handler:$netty")
    // Native transports are optional: the adapter probes for them and falls back to NIO.
    // For production on Linux add at runtime:
    //   runtimeOnly("io.netty:netty-transport-native-epoll:$netty:linux-x86_64")   (or linux-aarch_64)
    compileOnly("io.netty:netty-transport-native-epoll:$netty")
    compileOnly("io.netty:netty-transport-native-kqueue:$netty")
}
dependencies { testImplementation(project(":testing")) }
