description = "Kest queue store on Redis: jobs survive restarts and are shared by every instance"
dependencies {
    api(project(":queue"))
    api("redis.clients:jedis:5.2.0")
}
