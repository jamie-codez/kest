description = "Kest ORM JDBC engine shared by orm-postgres and orm-mysql: pooled connections, transactions, generated-mapper rows, SQL translation"
dependencies {
    api(project(":orm"))
    api("com.zaxxer:HikariCP:6.2.1")
}
