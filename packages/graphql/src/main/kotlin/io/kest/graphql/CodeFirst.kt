package io.kest.graphql

import io.kest.core.Discoverable
import kotlin.reflect.KClass

// Annotations for code-first schemas (see SdlGenerator). All are optional: without them the schema is inferred from the classes.

/** Names or describes the GraphQL type made from this class. `@GqlType(name = "Account", description = "A customer account")`. The runtime uses the name to tell which type an object is (interfaces, unions). */
@Target(AnnotationTarget.CLASS) @Retention(AnnotationRetention.RUNTIME)
annotation class GqlType(val name: String = "", val description: String = "")

/**
 * Describes a field (a constructor property), optionally marks it deprecated, and optionally gives it a schema [name] other than the Kotlin name:
 * `@GqlField(description = "Price in cents", deprecated = "use priceMinor")`, or `@GqlField(name = "full_name") val fullName: String` is `full_name` in the schema.
 * The name applies to output fields and to input fields alike; the value is still read from the Kotlin property.
 */
@Target(AnnotationTarget.PROPERTY, AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.FIELD) @Retention(AnnotationRetention.RUNTIME)
annotation class GqlField(val description: String = "", val deprecated: String = "", val name: String = "", val type: String = "", val nullable: Boolean = false)

/**
 * Gives a resolver parameter a schema argument [name] other than its Kotlin name: `@Query fun customers(@GqlArg("page_size") size: Int?)` is `customers(page_size: Int)`.
 * The Kotlin parameter still receives the value. Works on `@Query`, `@Mutation`, `@Subscription` and `@ResolveField` methods.
 * [type] writes the argument's GraphQL type instead of the inferred one: `@GqlArg("ids", type = "[ID!]!") ids: List<String>` is `ids: [ID!]!`.
 */
@Discoverable
@Target(AnnotationTarget.VALUE_PARAMETER) @Retention(AnnotationRetention.RUNTIME)
annotation class GqlArg(val name: String = "", val type: String = "")

/**
 * Makes a class an input type named exactly as the class (or [name]), with no `Input` suffix, as NestJS `@InputType()` does. Without it, a class used as an
 * argument is `<Name>Input`, so it does not clash with the output type of the same name.
 */
@Target(AnnotationTarget.CLASS) @Retention(AnnotationRetention.RUNTIME)
annotation class GqlInput(val name: String = "", val description: String = "")

/**
 * Makes a class a set of arguments: a resolver parameter of this type contributes the class's fields as its own arguments, as NestJS `@ArgsType()` does.
 * `@Query fun recipes(@Args args: RecipesArgs)` takes `recipes(skip: Int, take: Int)`. A field with a default value is optional in the schema, and a
 * field left out of the request gets its default when the object is built.
 */
@Target(AnnotationTarget.CLASS) @Retention(AnnotationRetention.RUNTIME)
annotation class GqlArgs

// The NestJS names, for code written the way the NestJS docs write it. Each one is the annotation it names:
// @ObjectType = @GqlType, @InputType = @GqlInput, @ArgsType = @GqlArgs, @Field = @GqlField, @Args = @GqlArg.
typealias ObjectType = GqlType
typealias InputType = GqlInput
typealias ArgsType = GqlArgs
typealias Field = GqlField
typealias Args = GqlArg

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
