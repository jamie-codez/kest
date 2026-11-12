description = "Kest health: database indicators for the ORM (PostgreSQL, MySQL, MongoDB): ping, pool and round-trip time, and Redis"
dependencies {
    api(project(":health"))
    api(project(":orm"))
    api(project(":orm-mongo"))
}
