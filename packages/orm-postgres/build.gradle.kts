description = "Kest ORM plugin for PostgreSQL: dialect, driver and the postgres(...) connection builder"
dependencies {
    api(project(":orm-sql"))
    api("org.postgresql:postgresql:42.7.4")
}
