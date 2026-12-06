package io.kest.orm

import io.kest.core.Token
import kotlin.reflect.KClass

/**
 * The injection token of an entity's repository, NestJS `getRepositoryToken(User)`. `OrmModule.forFeature(User::class)` registers the
 * repository under it and exports it, and `@InjectRepository(User::class)` looks it up
 * first. Override it in a test with `Kest.create<AppModule> { override(repositoryToken(User::class), fake) }`.
 */
fun repositoryToken(entity: KClass<*>, connection: String = ""): Token<Any> {
    val name = "Repository<${entity.qualifiedName ?: entity.java.name}>"
    // the same entity on two connections has two repositories: the key names the connection as it is written (blank means the
    // entity's own `@Entity(connection)`), so a lookup finds the registration for its connection and only that one
    val conn = connection.ifBlank { entityConnectionOf(entity) }
    return Token(if (conn.isEmpty()) name else "$name@$conn")
}

/**
 * The generated metadata object of an entity (`User_Entity`, one per `@Entity` class, made by the processor). Used by the `forFeature`
 * modules, which build repositories at run time from the entity class.
 */
@Suppress("UNCHECKED_CAST")
fun entityMetaOf(entity: KClass<*>): EntityMeta<Any> {
    val qualified = entity.qualifiedName ?: throw OrmException("${entity.java.name} has no name the processor could find; forFeature takes a named @Entity class")
    val pkg = qualified.substringBeforeLast('.', "")
    val metaName = (if (pkg.isEmpty()) "" else "$pkg.") + entity.simpleName + "_Entity"
    val meta = try { Class.forName(metaName, true, entity.java.classLoader).getField("INSTANCE").get(null) }
        catch (e: ReflectiveOperationException) { throw OrmException("${entity.simpleName} is not an @Entity class: no $metaName was generated (is the kest-processor applied, and does the class carry @Entity?)") }
    return meta as EntityMeta<Any>
}

/** The connection a `forFeature` repository uses when none is named: the entity's own `@Entity(connection = ...)`, else the default. */
fun entityConnectionOf(entity: KClass<*>): String = entity.java.getAnnotation(Entity::class.java)?.connection.orEmpty()
