plugins { id("com.google.devtools.ksp") }   // generates ConfigModule_Kest
description = "Kest config (NestJS ConfigModule): environment variables, .env, .properties, YAML and JSON files, custom loaders, validation, typed getters"
dependencies {
    implementation("com.fasterxml.jackson.core:jackson-databind:2.18.2")
    implementation("com.fasterxml.jackson.module:jackson-module-kotlin:2.18.2")
    implementation("com.fasterxml.jackson.dataformat:jackson-dataformat-yaml:2.18.2")
}
