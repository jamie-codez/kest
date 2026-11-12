description = "Kest microservices over NATS (NestJS Transport.NATS): subjects per pattern, native request/reply, queue groups"
dependencies {
    api(project(":microservices"))
    api("io.nats:jnats:2.20.5")
}
