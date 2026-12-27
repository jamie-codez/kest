plugins { id("com.google.devtools.ksp") }   // generates GraphQLModule_Kest
description = "Kest GraphQL (NestJS @nestjs/graphql, schema-first): @Query / @Mutation / @ResolveField resolvers and @BatchLoader data loaders over graphql-java, served at /graphql with a built-in explorer"
dependencies {
    api(project(":http-server"))
    api("com.graphql-java:graphql-java:22.3")
    api("com.graphql-java:java-dataloader:3.3.0")                     // DataLoader is in our public API (@BatchLoader parameters), so it is declared, not left to come transitively
    implementation("org.jetbrains.kotlin:kotlin-reflect:2.3.21")      // reads data classes to generate the schema
}
