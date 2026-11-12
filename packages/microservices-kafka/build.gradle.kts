description = "Kest microservices over Apache Kafka (NestJS Transport.KAFKA): a topic per pattern, reply topics for requests, consumer groups"
dependencies {
    api(project(":microservices"))
    api("org.apache.kafka:kafka-clients:3.8.0")
}
