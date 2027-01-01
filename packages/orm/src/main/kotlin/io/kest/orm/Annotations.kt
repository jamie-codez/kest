package io.kest.orm

import kotlin.reflect.KClass

// The processor reads these at build time and generates the entity mapper and repository implementations.

/**
 * A persisted class (a Kotlin data class, or a Java class). [value] is the table or collection; the default is the snake_case class name.
 * [connection] binds the entity to a datasource: a `@Repository` for it, and relations that point at it, use that connection unless they name another.
 */
@Target(AnnotationTarget.CLASS) @Retention(AnnotationRetention.RUNTIME)
annotation class Entity(val value: String = "", val connection: String = "")

/** The primary key. Maps to `_id` in document stores. */
@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class Id

/**
 * A base class whose properties every entity that extends it persists, like JPA's `@MappedSuperclass`. Put the shared fields in it
 * (id, slug, created_at, updated_at, deleted_at) as `var` properties with defaults, annotated as on an entity. The base is not an entity:
 * it has no table and needs no constructor arguments. Entities are still data classes, and the inherited properties are set after construction.
 * Kotlin entities only. A relation cannot be declared on the base.
 */
@Target(AnnotationTarget.CLASS) @Retention(AnnotationRetention.RUNTIME)
annotation class MappedSuperclass

/**
 * Describes the column of a property, like TypeORM's `@Column({ ... })`. Everything is optional.
 *  - [name]: column / field name (default: snake_case of the property name).
 *  - [nullable]: in Java, `false` marks a reference-typed field NOT NULL (Kotlin follows the declared type).
 *  - [type]: the SQL type written as-is in DDL, e.g. `"jsonb"`, `"varchar(40)"`, `"text"`, `"mediumtext"`. Reading and writing still follow the property's Kotlin type.
 *  - [length]: size of a string column (`VARCHAR(length)`); [precision] and [scale]: a decimal column (`NUMERIC(precision, scale)`).
 *  - [unique]: same as [Unique]. [index]: a plain index on this column (use [Index] for several columns).
 *  - [default]: an SQL expression used as the column default, written as-is: `"0"`, `"'draft'"`, `"CURRENT_TIMESTAMP"`.
 *  - [comment]: stored as the column comment.
 *  - [type] also accepts these TypeORM-style names: `simple-array` (a `List` or `Set` of strings, numbers, UUIDs or enums, stored as comma-separated text),
 *    `simple-json` (any value, stored as JSON text), `json` / `jsonb` (a `String` holding JSON, or any value stored as JSON), and for [Point] / [Geometry] properties
 *    a spatial type such as `POINT` / `geometry`.
 *  - [select], [insert], [update]: leave the column out of reads, inserts or updates. [transformer]: your own conversion.
 * SQL datastores only; MongoDB honours [name], [unique] and [index].
 */
@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class Column(
    val name: String = "", val nullable: Boolean = true,
    val type: String = "", val length: Int = 0, val precision: Int = 0, val scale: Int = 0,
    val unique: Boolean = false, val index: Boolean = false, val default: String = "", val comment: String = "",
    /** TypeORM `select: false`: the column is not loaded by finders (the property reads as null, so it must be nullable). Saving an entity whose value is null leaves the stored value alone. */
    val select: Boolean = true,
    /** TypeORM `insert: false`: left out of INSERT, so the database default applies. */
    val insert: Boolean = true,
    /** TypeORM `update: false`: never changed after the row is created. */
    val update: Boolean = true,
    /** TypeORM `transformer`: converts the property to and from what is stored, see [ColumnTransformer]. */
    val transformer: KClass<out ColumnTransformer<*, *>> = ColumnTransformer::class,
)

/**
 * An index over one or more properties of an entity, like TypeORM's `@Index(["a", "b"], { unique: true })`. Repeat it for several indexes.
 * A unique index over several properties is how you declare a composite unique constraint. [name] defaults to `idx_<table>_<columns>` / `uq_<table>_<columns>`.
 */
@Target(AnnotationTarget.CLASS) @Retention(AnnotationRetention.RUNTIME) @Repeatable
annotation class Index(vararg val value: String, val unique: Boolean = false, val name: String = "")

/** The database enforces uniqueness. A violating write throws [DuplicateKeyException]; no check-then-insert race. */
@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class Unique

/**
 * The key is generated, not supplied. A null id (or 0 for numbers) means "not saved yet".
 * [IdStrategy.AUTO] picks IDENTITY for Int/Long, UUID for UUID, OBJECT_ID for String.
 */
@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class Generated(val strategy: IdStrategy = IdStrategy.AUTO)

enum class IdStrategy { AUTO, IDENTITY, UUID, OBJECT_ID }

/**
 * Optimistic locking on a `Long` property. An update succeeds only if the stored version still equals the
 * entity's, then increments it; otherwise [OptimisticLockException]. This is what makes concurrent updates atomic.
 */
@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class Version

/**
 * Marks an interface extending [CrudRepository]. The processor generates `<Name>_Impl`, and listing the interface in a
 * module's `providers` registers it. The datastore (as named in [Orm]) comes from [value], else from `@Entity(connection = ...)`, else `default`.
 */
@Target(AnnotationTarget.CLASS) @Retention(AnnotationRetention.RUNTIME)
annotation class Repository(val value: String = "")

/**
 * Single-table inheritance. Put it on the abstract or sealed base class, which also carries `@Entity` (its table and connection).
 * Every `@ChildEntity` class shares that table; [column] holds the class of each row. The children must be data classes
 * declared in the same module as the base.
 */
@Target(AnnotationTarget.CLASS) @Retention(AnnotationRetention.RUNTIME)
annotation class TableInheritance(val column: String = "dtype")

/** A subclass of a `@TableInheritance` base. [value] is what it stores in the column (default: the class's simple name). */
@Target(AnnotationTarget.CLASS) @Retention(AnnotationRetention.RUNTIME)
annotation class ChildEntity(val value: String = "")

/** The older form of `io.kest.orm.jdbc.SqlQuery`: a hand-written SQL statement with `:name` parameters, and no count query, paging or `@Modifying`. SQL datastores only. */
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class NativeQuery(val value: String)

// ---- Relations. Declared on a property that is NOT stored (give it a default value); loaded only when you ask: repo.findWith(id, "pets"). ----

/** What saving or deleting an entity does to the entities in a relation property, see [OneToMany.cascade]. */
enum class Cascade {
    /** `save(parent)` also saves the children in the relation property, with their foreign key set to the parent's id, in one transaction (when they share the parent's database). */
    PERSIST,
    /** `deleteById(parent)` first deletes the children (and their own REMOVE-cascaded children), in one transaction (when they share the parent's database). */
    REMOVE,
}

/**
 * The children are the target rows whose [mappedBy] property holds this entity's id: `@OneToMany(Pet::class, "ownerId") val pets: List<Pet> = emptyList()`.
 * Type the property `Lazy<List<Pet>>` (default `lazyOf(emptyList())`) to load it on first access instead of on request: `owner.pets.value` runs one query.
 * With [cascade] the parent's save / delete carries the children along.
 * With [orphanRemoval] (needs `PERSIST` and a nullable property `List<Pet>? = null`, where `null` means "not loaded"), saving the parent deletes the stored children that are no longer in the list.
 * Add [JoinTable] to keep the links in a separate table instead of a column on the child. */
@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class OneToMany(val target: KClass<*>, val mappedBy: String = "", val connection: String = "", val cascade: Array<Cascade> = [], val orphanRemoval: Boolean = false)

/**
 * The parent is the target row whose id is held in this entity's [joinColumn] property: `@ManyToOne(Team::class, "teamId") val team: Team? = null`.
 * Add [JoinTable] (and leave [joinColumn] empty) to keep the link in a junction table. [cascade] `PERSIST` saves the parent first and sets the foreign key. */
@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class ManyToOne(val target: KClass<*>, val joinColumn: String = "", val connection: String = "", val cascade: Array<Cascade> = [])

/**
 * A row on each side. The side that holds the foreign key names that property in [joinColumn], and the property must be [Unique]:
 * `@OneToOne(Profile::class, joinColumn = "profileId") val profile: Profile? = null`, with `@Unique val profileId: String = ""` beside it.
 * The other side names the same property in [mappedBy] and reads the row back: `@OneToOne(User::class, mappedBy = "profileId") val user: User? = null`.
 * The relation property is nullable: `null` means "not loaded", so a save leaves that row alone. [cascade] `PERSIST` on the side that holds
 * the key saves the other row first; on the other side it saves the row with the key set.
 * Add [JoinTable] (and leave [joinColumn] and [mappedBy] empty) to keep the link in a junction table; each side then has at most one link.
 */
@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class OneToOne(val target: KClass<*>, val mappedBy: String = "", val joinColumn: String = "", val connection: String = "", val cascade: Array<Cascade> = [])

/**
 * Many to many through a join entity [through] that has a [joinParent] property (this entity's id) and a [joinChild] property (the target's id):
 * `@ManyToMany(Skill::class, through = PlayerSkill::class, joinParent = "playerId", joinChild = "skillId") val skills: List<Skill> = emptyList()`.
 * Or let Kest keep the links in a junction table of its own, with no join entity to write: `@ManyToMany(Skill::class) @JoinTable val skills: List<Skill>? = null`.
 */
@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class ManyToMany(val target: KClass<*>, val through: KClass<*> = Unit::class, val joinParent: String = "", val joinChild: String = "", val connection: String = "", val throughConnection: String = "", val cascade: Array<Cascade> = [])

/**
 * Keeps the links of a relation in a junction table that Kest creates and manages, like TypeORM's `@JoinTable()`. Put it on a [ManyToMany], [OneToMany] or [ManyToOne] property:
 *  - many to many: any number of links on both sides;
 *  - one to many: each child can be linked to one parent only (a unique constraint on the child column);
 *  - many to one: each owner can be linked to one parent only (a unique constraint on the owner column).
 * The table has its own key, the two id columns, and a unique constraint over the pair. Write links with `repo.link(id, "skills", skillId)`, or save a parent whose relation is loaded with `cascade = [Cascade.PERSIST]`.
 * To see the same links from the other entity, declare a relation there with the same [name] and the two columns swapped.
 * [name] defaults to `<table>_<property>`; [joinColumn] holds this entity's id (default `<table>_id`), [inverseJoinColumn] the other's (default `<target table>_id`).
 */
@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class JoinTable(val name: String = "", val joinColumn: String = "", val inverseJoinColumn: String = "", val connection: String = "")

/** Set to the current time when the row is first saved (TypeORM `@CreateDateColumn`). An `Instant` or `LocalDateTime` property. */
@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class CreateDate

/** Set to the current time on every save (TypeORM `@UpdateDateColumn`). */
@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class UpdateDate

/**
 * Soft delete (TypeORM `@DeleteDateColumn`): a nullable `Instant` or `LocalDateTime`. `deleteById` / `delete` then stamp it instead of removing the row, and every read
 * (`findById`, `findAll`, derived queries, counts, relations) skips stamped rows. `repo.restore(id)` clears it, `repo.hardDelete(id)` really deletes,
 * `repo.findAllIncludingDeleted()` and `repo.findByIdIncludingDeleted(id)` look at everything.
 */
@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class DeleteDate
