package io.kest.core

import kotlin.reflect.KClass

/**
 * Declares a module: a unit of encapsulation, like a NestJS @Module.
 *
 * BINARY retention on purpose: the KSP processor must be able to read this annotation
 * from *compiled* library modules (libs in a monorepo), not only from source.
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
annotation class Module(
    /** Modules whose exported providers this module may use. */
    val imports: Array<KClass<*>> = [],
    /** @Injectable classes owned by this module. */
    val providers: Array<KClass<*>> = [],
    /** @Controller classes owned by this module. */
    val controllers: Array<KClass<*>> = [],
    /** Providers (or imported modules, to re-export) visible to modules that import this one. */
    val exports: Array<KClass<*>> = [],
    /** If true, this module's exports are visible everywhere without importing it. */
    val global: Boolean = false,
    /**
     * Imports that may form a cycle (NestJS `forwardRef(() => OtherModule)` in `imports`): `A` imports `B` normally and `B` lists `A` here.
     * They behave like `imports` (their exports are visible), but are not counted when the build checks for circular module imports.
     */
    val forwardImports: Array<KClass<*>> = [],
)

/** Marks a class the container may construct. Constructor parameters are injected. Can also mark your own annotation, which then makes any class it is put on injectable (a stereotype, like `@Resolver`). */
@Target(AnnotationTarget.CLASS, AnnotationTarget.ANNOTATION_CLASS)
@Retention(AnnotationRetention.RUNTIME)
annotation class Injectable(
    /** Extra types (interfaces / supertypes) this class can be requested as. */
    val binds: Array<KClass<*>> = [],
    val scope: Scope = Scope.SINGLETON,
)

/** A controller is a provider that also owns routes (routing arrives in the HTTP slice). */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
annotation class Controller(
    val value: String = "",
    /** Serve this controller only for requests to this host, like NestJS sub-domain routing: `host = ":tenant.example.com"`. A `:name` label matches any one label and is read with `@HostParam("name")`. */
    val host: String = "",
    /** Puts a version in front of every route of the controller: `@Controller("users", version = "v1")` serves `/v1/users`. Unlike `enableVersioning`, it needs no configuration. */
    val version: String = "",
)

/**
 * A type the application supplies when it starts (`Kest.run<AppModule> { override<Orm>(orm) }`) instead of the container
 * constructing it. The processor accepts it as a dependency anywhere; a missing instance fails at boot, not at compile time.
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
annotation class Provided

/** Injects the provider registered under a [Token]: `class Db(@Inject("db.url") val url: String)`. */
@Target(AnnotationTarget.VALUE_PARAMETER)
@Retention(AnnotationRetention.RUNTIME)
annotation class Inject(val value: String)

enum class Scope {
    /** One instance per container (default). */
    SINGLETON,

    /**
     * A new instance for every HTTP request, shared by everything handled in that request. A provider that depends on a
     * request-scoped one becomes request-scoped too. It may inject `HttpContext` or `HttpRequest`.
     */
    REQUEST,

    /** A new instance every time it is resolved. */
    TRANSIENT,
}
