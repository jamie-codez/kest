package io.kest.graphql

import kotlin.reflect.KClass

// Annotations for code-first schemas (see SdlGenerator). All are optional: without them the schema is inferred from the classes.

/** Names or describes the GraphQL type made from this class. `@GqlType(name = "Account", description = "A customer account")`. The runtime uses the name to tell which type an object is (interfaces, unions). */
@Target(AnnotationTarget.CLASS) @Retention(AnnotationRetention.RUNTIME)
annotation class GqlType(val name: String = "", val description: String = "")

/** Describes a field (a constructor property) and optionally marks it deprecated: `@GqlField(description = "Price in cents", deprecated = "use priceMinor")`. */
@Target(AnnotationTarget.PROPERTY, AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.FIELD) @Retention(AnnotationRetention.RUNTIME)
annotation class GqlField(val description: String = "", val deprecated: String = "")

/** Keeps a property out of the schema (a password hash, an internal flag). */
@Target(AnnotationTarget.PROPERTY, AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.FIELD) @Retention(AnnotationRetention.RUNTIME)
annotation class GqlIgnore

/**
 * Makes a Kotlin interface a GraphQL `interface`. The classes that implement it become `type X implements ThisInterface`; name them in [implementations]
 * (or make the interface `sealed`, and they are found by themselves) so they are in the schema even when no query returns them directly.
 * ```
 * @GqlInterface(implementations = [Dog::class, Cat::class]) interface Animal { val name: String }
 * ```
 */
@Target(AnnotationTarget.CLASS) @Retention(AnnotationRetention.RUNTIME)
annotation class GqlInterface(val implementations: Array<KClass<*>> = [], val description: String = "")

/**
 * Makes a class or interface a GraphQL `union` of its [members]. A `sealed` class or interface needs no list: its subclasses are the members.
 * ```
 * @GqlUnion sealed interface SearchResult;  data class Book(...) : SearchResult;  data class Author(...) : SearchResult
 * ```
 */
@Target(AnnotationTarget.CLASS) @Retention(AnnotationRetention.RUNTIME)
annotation class GqlUnion(val members: Array<KClass<*>> = [], val description: String = "")
