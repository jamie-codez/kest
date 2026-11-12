description = "Kest throttler counters on Redis: rate limits shared by every instance, counted atomically"
dependencies {
    api(project(":throttler"))
    api("redis.clients:jedis:5.2.0")
}
