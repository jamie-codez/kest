plugins { id("com.google.devtools.ksp") }   // generates OrmModule_Kest
description = "Kest ORM core: entities, repositories, query model, transactions and a multi-database registry. Pick datastores with orm-postgres, orm-mysql, orm-mongo"
dependencies {
    api(project(":cache"))   // the query cache's stores: CacheStore and its providers
    implementation("com.fasterxml.jackson.core:jackson-databind:2.18.2")
    implementation("com.fasterxml.jackson.module:jackson-module-kotlin:2.18.2")
    implementation("com.fasterxml.jackson.datatype:jackson-datatype-jsr310:2.18.2")
}
