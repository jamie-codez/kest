description = "Kest microservices over Redis pub/sub (NestJS Transport.REDIS)"
dependencies {
    api(project(":microservices"))
    api("redis.clients:jedis:5.2.0")
}
