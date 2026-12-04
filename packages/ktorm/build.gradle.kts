plugins { id("com.google.devtools.ksp") }   // generates KtormModule_Kest
description = "Kest Ktorm: the Ktorm ORM over a pooled JDBC connection (PostgreSQL, MySQL, H2...). Inject Database, or KtormService for the pool. Migrations with KtormMigrator"
dependencies {
    api(project(":core"))
    api(project(":orm-migrations"))   // KtormMigrator runs the same migrations as the Orm Migrator
    api("org.ktorm:ktorm-core:4.2.1")
    api("com.zaxxer:HikariCP:6.2.1")
    // Pagination needs a dialect: add ktorm-support-postgresql or ktorm-support-mysql to your build, and Ktorm detects it.
    testImplementation("org.ktorm:ktorm-support-postgresql:4.2.1")
    testImplementation("org.postgresql:postgresql:42.7.4")
    testImplementation("com.h2database:h2:2.4.240")
}
