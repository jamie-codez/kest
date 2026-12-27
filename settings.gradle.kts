rootProject.name = "kest"

// A package is any directory under packages/ that contains a build.gradle.kts.
// Drop one in (see tools/new-package.sh) and it is built, tested, versioned and published. No edits here.
val packageDirs = file("packages").listFiles { f -> f.isDirectory && File(f, "build.gradle.kts").exists() }
    ?.sortedBy { it.name } ?: emptyList()

include(":bom")
packageDirs.forEach { dir ->
    include(":${dir.name}")
    project(":${dir.name}").projectDir = dir
}

// Sample apps are not published.
include(":examples:basic")
include(":examples:store-api")
include(":examples:notifications-system")
include(":examples:java-api")
include(":examples:scala-api")
include(":examples:groovy-api")
include(":examples:parity")
include(":examples:microservices-tests")
include(":examples:platform-tests")
include(":examples:tutorials")
include(":bench")
