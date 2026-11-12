description = "Kest WebSocket adapter on Redis pub/sub: broadcasts and room messages reach clients on every instance"
dependencies {
    api(project(":websocket"))
    api("redis.clients:jedis:5.2.0")
}
