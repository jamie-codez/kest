plugins { id("com.google.devtools.ksp") }   // generates MicroservicesModule_Kest
description = "Kest microservices (NestJS @nestjs/microservices): @MessagePattern / @EventPattern handlers, ClientProxy, TCP transport. Broker transports are separate packages"
dependencies { api(project(":http-server")) }   // for Codec and HttpException
