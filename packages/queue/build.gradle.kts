plugins { id("com.google.devtools.ksp") }   // generates QueueModule_Kest
description = "Kest queues (NestJS @nestjs/bullmq): @Processor / @Process workers, delayed and repeatable (interval or cron) jobs, retries with backoff, priorities, a rate limiter. In-memory store here, Redis store in queue-redis"
dependencies {
    api(project(":http-server"))   // for the Codec that stores job data as JSON
    api(project(":schedule"))      // cron expressions for repeatable jobs
}   // for the Codec that stores job data as JSON
