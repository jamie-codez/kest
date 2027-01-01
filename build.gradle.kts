import org.gradle.api.publish.PublishingExtension
import org.gradle.api.publish.maven.MavenPublication
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.jvm.toolchain.JavaToolchainService

// Versions are placeholders: bump to the latest Kotlin and the matching KSP / library releases.
plugins {
    kotlin("jvm") version "2.3.21" apply false
    kotlin("plugin.serialization") version "2.3.21" apply false
    id("com.google.devtools.ksp") version "2.3.13" apply false
    id("org.jetbrains.dokka-javadoc") version "2.0.0" apply false     // javadoc for Kotlin sources: the javadoc jar is empty without it
}

allprojects { repositories { mavenCentral() } }

/**
 * Conventions shared by every package under packages/.
 * A package's own build.gradle.kts should only list what is special about it.
 */
val packageNames = file("packages").listFiles { f -> f.isDirectory && File(f, "build.gradle.kts").exists() }!!.map { it.name }.toSet()
val noCoreDependency = setOf("core", "processor")   // everything else depends on core automatically

/**
 * The Java version the tests run on: `./gradlew test -Pkest.testJava=21`. Code is always compiled to Java 11 bytecode,
 * so running the same tests on 11, 17, 21 and 25 checks that the one build works on each.
 */
val testJava: Int = (findProperty("kest.testJava") as String?)?.toInt() ?: 11


// ---- publishing: shared by every package and the BOM ----
fun org.gradle.api.publish.maven.MavenPom.kestPomMetadata() {
    url.set("https://github.com/jamie-codez/kest")
    inceptionYear.set("2026")
    licenses { license { name.set("Apache-2.0"); url.set("https://www.apache.org/licenses/LICENSE-2.0") } }
    developers { developer { id.set("jamie-codez"); name.set("Jamie"); url.set("https://github.com/jamie-codez") } }
    scm {
        url.set("https://github.com/jamie-codez/kest")
        connection.set("scm:git:https://github.com/jamie-codez/kest.git")
        developerConnection.set("scm:git:ssh://git@github.com/jamie-codez/kest.git")
    }
    issueManagement { system.set("GitHub"); url.set("https://github.com/jamie-codez/kest/issues") }
}

/**
 * Where `./gradlew publish` sends artifacts:
 *  - the local folder build/local-repo (always, for trying a release on your machine);
 *  - GitHub Packages, only when GITHUB_TOKEN is set (CI), so a local publish can never push to the registry by accident;
 *  - any repository you name with -Pkest.repo.url=... and KEST_REPO_USER / KEST_REPO_PASSWORD.
 */
fun PublishingExtension.kestRepositories() {
    repositories {
        maven {
            name = "local"
            url = uri(rootProject.layout.buildDirectory.dir("local-repo").get().asFile.toURI())
        }
        System.getenv("GITHUB_TOKEN")?.let { token ->
            maven {
                name = "GitHubPackages"
                url = uri("https://maven.pkg.github.com/jamie-codez/kest")
                credentials { username = System.getenv("GITHUB_ACTOR") ?: "jamie-codez"; password = token }
            }
        }
        findProperty("kest.repo.url")?.let { custom ->
            maven {
                name = "custom"
                url = uri(custom)
                val user = System.getenv("KEST_REPO_USER"); val pass = System.getenv("KEST_REPO_PASSWORD")
                if (user != null && pass != null) credentials { username = user; password = pass }
            }
        }
    }
}

// Every test task, in packages, examples and bench, runs on the chosen Java; the code itself is compiled to Java 11.
subprojects {
    tasks.withType<Test>().configureEach {
        javaLauncher.set(project.extensions.getByType(JavaToolchainService::class.java).launcherFor { languageVersion.set(JavaLanguageVersion.of(testJava)) })
        // Tests that skip themselves when a database is down must run on every build: a cached skip would hide a database that is now up.
        outputs.cacheIf("tests depend on services outside the build") { false }
    }
}

configure(subprojects.filter { it.name in packageNames }) {
    apply(plugin = "org.jetbrains.kotlin.jvm")
    apply(plugin = "java-library")
    apply(plugin = "maven-publish")

    extensions.configure<KotlinJvmProjectExtension> {
        jvmToolchain(11)
        // Kotlin interface methods with bodies become real Java default methods, so Java classes can implement Kotlin interfaces.
        compilerOptions { freeCompilerArgs.add("-Xjvm-default=all") }
    }
    extensions.configure<JavaPluginExtension> { withSourcesJar(); withJavadocJar() }
    apply(plugin = "org.jetbrains.dokka-javadoc")
    // The javadoc jar holds Dokka's output for the Kotlin sources (the Java javadoc task only sees the few Java files).
    // withJavadocJar() copies the javadoc task's output directory into the jar, even when the task is disabled. Its directory
    // is kept stale from before it was disabled (an extra element-list), so the jar would copy two of them and fail. Point the
    // disabled task at Dokka's directory, so the jar copies that one directory once.
    tasks.named<org.gradle.api.tasks.javadoc.Javadoc>("javadoc") {
        enabled = false
        destinationDir = layout.buildDirectory.dir("dokka/javadoc").get().asFile
    }
    tasks.named<org.gradle.jvm.tasks.Jar>("javadocJar") { dependsOn("dokkaGeneratePublicationJavadoc") }

    if (name !in noCoreDependency) dependencies.add("api", dependencies.project(mapOf("path" to ":core")))
    // Any package that applies KSP (because it declares @Module classes, entities, DTOs...) gets the Kest processor.
    // Test sources are processed too, so a test can declare its own @Module and @Controller classes.
    pluginManager.withPlugin("com.google.devtools.ksp") {
        dependencies.add("ksp", dependencies.project(mapOf("path" to ":processor")))
        dependencies.add("kspTest", dependencies.project(mapOf("path" to ":processor")))
    }

    // Every package may carry unit tests under src/test; the ones that need real servers skip themselves when they are absent.
    dependencies {
        "testImplementation"(kotlin("test"))
        "testImplementation"("org.junit.jupiter:junit-jupiter:5.11.3")
        "testRuntimeOnly"("org.junit.platform:junit-platform-launcher")
    }
    tasks.withType<Test>().configureEach { useJUnitPlatform() }

    extensions.configure<PublishingExtension> {
        publications {
            create<MavenPublication>("maven") {
                from(components["java"])
                pom {
                    name.set("Kest ${project.name}")
                    description.set(project.description ?: "Kest framework package: ${project.name}")
                    kestPomMetadata()
                }
            }
        }
        kestRepositories()
    }
}

// The BOM is published like a package, with the same metadata and repositories.
project(":bom") {
    pluginManager.withPlugin("maven-publish") {
        extensions.configure<PublishingExtension> {
            publications.withType<MavenPublication>().configureEach { pom { kestPomMetadata() } }
            kestRepositories()
        }
    }
}
