description = "Kest session store on Redis: sessions that survive restarts and follow a visitor across instances"
dependencies {
    api(project(":http-server"))
    api("redis.clients:jedis:5.2.0")
}
