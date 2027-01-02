package io.kest.core

import kotlin.reflect.KClass

/** Which copy of the source classes a [MappedType] makes. The NestJS helper it stands for is in each constant's doc. */
enum class MappedKind {
    /** `PartialType(CreateUserDto)`: every property becomes optional (nullable, default `null`). */
    PARTIAL,
    /** `PickType(User, ["id", "name"])`: only the listed properties, with their types. */
    PICK,
    /** `OmitType(User, ["password"])`: every property except the listed ones. */
    OMIT,
    /** `IntersectionType(A, B)`: the properties of all the sources together. */
    INTERSECTION,
}

/**
 * A DTO made from other classes, as NestJS `@nestjs/mapped-types` makes them. Kotlin cannot extend a class's properties the way a
 * TypeScript mapped type does, so the declaration is a marker and the processor writes the class:
 *
 * ```kotlin
 * @MappedType(MappedKind.PARTIAL, of = [CreateUserDto::class], name = "UpdateUserDto")
 * interface UpdateUserDtoSpec
 * ```
 *
 * The processor generates `UpdateUserDto` in the marker's package. A data-class source gives a `data class`, and a regular class gives a
 * regular `class` (with several sources, the first one decides). The properties are the constructor properties and the body properties
 * with a backing field of the sources; their types are kept, and so are their `io.kest.validation` annotations. Computed and private
 * body properties are not copied. Default values are not copied (except `null` for [MappedKind.PARTIAL]), so a picked property that had a
 * default is required in the new class.
 *
 * @property of the source classes (one for PARTIAL, PICK and OMIT; one or more for INTERSECTION).
 * @property name the name of the generated class.
 * @property fields the property names PICK keeps or OMIT removes.
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.SOURCE)
annotation class MappedType(
    val kind: MappedKind,
    val of: Array<KClass<*>>,
    val name: String,
    val fields: Array<String> = [],
)
