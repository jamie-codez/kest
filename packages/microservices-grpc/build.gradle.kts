description = "Kest microservices over gRPC (NestJS Transport.GRPC): .proto files loaded at runtime, @GrpcMethod handlers, unary and streaming calls"
dependencies {
    api(project(":microservices"))
    api("io.grpc:grpc-netty-shaded:1.68.1")
    api("io.grpc:grpc-stub:1.68.1")
    api("io.grpc:grpc-api:1.68.1")
    api("io.grpc:grpc-services:1.68.1")   // health checking and server reflection: HealthStatusManager, ProtoReflectionService
    // grpc-services declares these at runtime only, but the descriptors and health types are part of this module's API. Versions as grpc 1.68.1 pins them.
    api("io.grpc:grpc-protobuf:1.68.1")
    api("com.google.protobuf:protobuf-java:3.25.5")
    api("com.squareup.wire:wire-schema-jvm:5.1.0")
    implementation("org.jetbrains.kotlin:kotlin-reflect:2.3.21")      // reads data classes to write the .proto file (ProtoGenerator)
}
