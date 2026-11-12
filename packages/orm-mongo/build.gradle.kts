description = "Kest ORM plugin for MongoDB: document mapping from the same generated entity metadata, transactions, the mongo(...) connection builder"
dependencies {
    api(project(":orm"))
    api("org.mongodb:mongodb-driver-sync:5.2.1")
}
