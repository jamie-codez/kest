package io.kest.reflect

import java.lang.reflect.GenericArrayType
import java.lang.reflect.ParameterizedType
import java.lang.reflect.Type
import java.lang.reflect.TypeVariable
import java.lang.reflect.WildcardType
import kotlin.reflect.KType
import kotlin.reflect.KTypeProjection
import kotlin.reflect.full.createType

/** A Java `Type` (what reflection reports for a parameter or a return value) as the `KType` the codec and the pipes work with. */
internal fun Type.toKType(nullable: Boolean = false): KType = when (this) {
    is Class<*> -> when {
        isArray -> Array<Any>::class.createType(listOf(KTypeProjection.invariant(componentType.toKType())), nullable)
        else -> kotlin.createType(typeParameters.map { KTypeProjection.STAR }, nullable)
    }
    is ParameterizedType -> (rawType as Class<*>).kotlin.createType(actualTypeArguments.map { KTypeProjection.invariant(it.toKType()) }, nullable)
    is WildcardType -> (upperBounds.firstOrNull() ?: Any::class.java).toKType(nullable)
    is TypeVariable<*> -> (bounds.firstOrNull() ?: Any::class.java).toKType(nullable)
    is GenericArrayType -> Array<Any>::class.createType(listOf(KTypeProjection.invariant(genericComponentType.toKType())), nullable)
    else -> Any::class.createType(emptyList(), nullable)
}

internal val Type.rawClass: Class<*> get() = when (this) {
    is Class<*> -> this
    is ParameterizedType -> rawType as Class<*>
    is WildcardType -> (upperBounds.firstOrNull() ?: Any::class.java).rawClass
    is TypeVariable<*> -> (bounds.firstOrNull() ?: Any::class.java).rawClass
    else -> Any::class.java
}
