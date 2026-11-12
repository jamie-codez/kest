description = "Kest cache store on Caffeine: a fast in-process cache with size-based eviction (W-TinyLFU) and per-entry expiry"
dependencies {
    api(project(":cache"))
    api("com.github.ben-manes.caffeine:caffeine:3.1.8")
}
