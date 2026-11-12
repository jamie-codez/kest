plugins { id("com.google.devtools.ksp") }   // generates WebSocketModule_Kest
description = "Kest WebSockets (NestJS @nestjs/websockets): @WebSocketGateway classes with @SubscribeMessage handlers, rooms, broadcast. Needs the Netty engine"
dependencies { api(project(":http-server")) }
