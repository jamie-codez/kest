description = "Kest microservices over RabbitMQ (NestJS Transport.RMQ): a queue per service, RPC with reply queues"
dependencies {
    api(project(":microservices"))
    api("com.rabbitmq:amqp-client:5.21.0")
}
