plugins { id("com.google.devtools.ksp") }   // generates KtormModule_Kest
description = "Kest Ktorm: the Ktorm ORM over a pooled JDBC connection (PostgreSQL, MySQL, H2...). Inject Database, or KtormService for the pool"
dependencies {
    api(project(":core"))
    api("org.ktorm:ktorm-core:4.2.1")
    api("com.zaxxer:HikariCP:6.2.1")
    testImplementation("com.h2database:h2:2.4.240")
}
