description = "Kest ORM plugin for MySQL / MariaDB: dialect, driver and the mysql(...) connection builder"
dependencies {
    api(project(":orm-sql"))
    api("com.mysql:mysql-connector-j:9.1.0")
}
