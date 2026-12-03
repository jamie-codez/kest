description = "Kest microservices over gRPC (NestJS Transport.GRPC): .proto files loaded at runtime, @GrpcMethod handlers, unary and streaming calls"
dependencies {
    api(project(":microservices"))
    api("io.grpc:grpc-netty-shaded:1.68.1")
    api("io.grpc:grpc-stub:1.68.1")
    api("io.grpc:grpc-api:1.68.1")
    api("com.squareup.wire:wire-schema-jvm:5.1.0")
    implementation("org.jetbrains.kotlin:kotlin-reflect:2.3.21")      // reads data classes to write the .proto file (ProtoGenerator)
}
