description = "Kest cache store on Redis: one cache shared by every instance, with native expiry"
dependencies {
    api(project(":cache"))
    api("redis.clients:jedis:5.2.0")
}
