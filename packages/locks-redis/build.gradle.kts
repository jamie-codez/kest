description = "Kest locks on Redis: safe across instances (SET NX PX, token-checked release, renewal)"
dependencies {
    api(project(":locks"))
    api("redis.clients:jedis:5.2.0")
}
