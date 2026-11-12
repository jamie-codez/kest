description = "Kest microservices over MQTT (NestJS Transport.MQTT): a topic per pattern, reply topics for requests"
dependencies {
    api(project(":microservices"))
    api("org.eclipse.paho:org.eclipse.paho.client.mqttv3:1.2.5")
}
