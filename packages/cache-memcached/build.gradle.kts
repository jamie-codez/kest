description = "Kest cache store on Memcached (spymemcached): shared by every instance, with a namespace so clear() never flushes a server other applications use"
dependencies {
    api(project(":cache"))
    api("net.spy:spymemcached:2.12.3")
}
