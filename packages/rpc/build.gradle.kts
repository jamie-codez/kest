description = "Kest RPC (tRPC-style): typed procedures, @Query and @Mutation methods served as JSON over HTTP in the tRPC wire format, a Kotlin client, and the TypeScript types for a web client"
dependencies {
    api(project(":http-server"))
    implementation("org.jetbrains.kotlin:kotlin-reflect:2.3.21")      // reads the parameters and properties to type the procedures
}
