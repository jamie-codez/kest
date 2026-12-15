package io.kest.cli

/**
 * Where the Kest artifacts come from. JitPack is the default: it builds a release tag on the first request, and it needs no token.
 * GitHub Packages serves the same artifacts under `io.kest.framework`, but it needs a token with `read:packages`, even for a public repository.
 * LOCAL is a checkout published with `./gradlew publishToMavenLocal`: the same `io.kest.framework` group, read from `mavenLocal()`.
 */
enum class KestSource(val group: String) {
    JITPACK("com.github.jamie-codez.kest"),
    GITHUB("io.kest.framework"),
    LOCAL("io.kest.framework");

    /**
     * The version as this source names it. A JitPack build is a git tag, so release 2.1.0 is `v2.1.0`; GitHub Packages publishes a release without the tag's `v`;
     * mavenLocal holds whatever version the checkout was published with, so it is passed through unchanged.
     */
    fun versionOf(version: String): String = when (this) {
        JITPACK -> if (version.startsWith("v")) version else "v$version"
        GITHUB -> version.removePrefix("v")
        LOCAL -> version
    }

    /** The coordinate of [artifact] at [version], as a Gradle dependency: `group:artifact:version`. */
    fun coordinate(artifact: String, version: String): String = "$group:$artifact:${versionOf(version)}"

    /** The Gradle lines that let a build resolve these artifacts (after `mavenCentral()` and `mavenLocal()`), indented by [indent]. */
    fun repositoryLines(indent: String): List<String> = when (this) {
        LOCAL -> emptyList()   // mavenLocal() is already in the build
        JITPACK -> listOf(
            "${indent}maven { url = uri(\"https://jitpack.io\") }   // Kest is built on JitPack from its release tag: no token needed",
        )
        GITHUB -> listOf(
            "${indent}maven {                                    // Kest releases are on GitHub Packages, which needs a token (scope read:packages)",
            "$indent    url = uri(\"https://maven.pkg.github.com/jamie-codez/kest\")",
            "$indent    credentials {",
            "$indent        username = providers.gradleProperty(\"gpr.user\").orNull ?: System.getenv(\"GITHUB_ACTOR\")",
            "$indent        password = providers.gradleProperty(\"gpr.token\").orNull ?: System.getenv(\"GITHUB_TOKEN\")",
            "$indent    }",
            "$indent}",
        )
    }

    companion object {
        /** `--repo jitpack|github|local`: JitPack when the flag is not given. */
        fun of(flag: String?): KestSource = when (flag ?: "jitpack") {
            "jitpack" -> JITPACK
            "github" -> GITHUB
            "local" -> LOCAL
            else -> fail("--repo must be jitpack, github or local")
        }

        /** The source a build file already uses, so a dependency added to it matches its others. JitPack when it names neither. */
        fun inBuild(text: String): KestSource = if (GITHUB.group in text) GITHUB else JITPACK
    }
}
