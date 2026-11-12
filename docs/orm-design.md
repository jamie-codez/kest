# ORM design (`orm`, `orm-*` drivers)

Status: **first version implemented** (`orm`, `orm-sql`, `orm-postgres`, `orm-mysql`, `orm-mongo`), tested on all three databases; not yet benchmarked.
Built as designed: data mapper, generated mappers and derived queries, HikariCP, per-query SQL cache, `saveAll` as one transaction.
Different from the sketch below: the repository interface extends `CrudRepository<E, ID>` and is registered like any provider; non-native `@Query` is not implemented (derived names and `@NativeQuery` are); `@Transactional` is a function, `orm.transaction(conn) { }`; Mongo was added as a second datastore kind; `@Version` and `@Unique` provide the atomic-update guarantees. Relations, migrations and the benchmark are still open.

## Goal

JPA/TypeORM ergonomics with the speed of hand-written JDBC. Speed wins when they conflict.

## Why not copy JPA's runtime model

Most JPA overhead comes from the persistence context: proxies, dirty checking via snapshots, lazy-loading, reflection, and runtime query parsing. Kest's ORM is a **data mapper**:

- No persistence context, no dirty checking, no proxies, no lazy loading. Entities are plain classes; saving is explicit (`repo.save(e)`).
- Relations are loaded explicitly (join or batched second query), never implicitly.
- The KSP processor generates, per entity: table metadata, column list, a `RowMapper` (typed `ResultSet` reads by index, no reflection), and insert/update binders.

## Queries

```kotlin
@Entity("users")
data class User(@Id val id: Long, val email: String, val active: Boolean)

@Repository
interface UserRepository : CrudRepository<User, Long> {
    fun findByEmail(email: String): User?                       // derived: translated at compile time

    @Query("select u from User u where u.active = :active order by u.id")
    fun listActive(active: Boolean): List<User>                 // translated to SQL at compile time

    @Query("select id, email from users where email like :p", native = true)
    fun searchRaw(p: String): List<UserRow>                     // passed through untouched
}
```

- **Derived and non-native `@Query`**: parsed and translated to SQL **by the processor at compile time**. Runtime does zero parsing. Unknown properties are compile errors.
- **`native = true`**: SQL is passed to the driver as written, with named parameters (`:name`) rewritten to `?` at compile time. Results map to entities or to generated projection mappers.
- A programmatic `sql("...")` / typed query builder is available for dynamic queries.

## Runtime path

- HikariCP pool (the one well-justified dependency).
- Prepared statements cached per connection; SQL strings are constants, so no string building per call.
- Mapping by column index through generated code.
- Batching: `saveAll` uses JDBC batches (`rewriteBatchedStatements` / `reWriteBatchedInserts` where supported).
- Virtual threads: blocking JDBC is acceptable; pool size is the concurrency limit, so pool pinning/synchronized drivers must be checked.
- Transactions: `@Transactional` generated as a wrapper (no proxy), bound to the current virtual thread.

## Open decision

Own the whole stack, or start by generating code on top of **jOOQ/Exposed** and replace parts later? Writing a dialect-correct SQL translator plus migrations is large. Recommendation: build the compile-time layer and repositories first against plain JDBC for PostgreSQL only; add dialects once the benchmark (TechEmpower `db` / `queries` / `updates`) is good. Migrations (`orm-migrations`) are a separate package.

## How speed will be proven

Same bench app as `docs/performance.md`, comparing against hand-written JDBC (the ceiling), Exposed, jOOQ, Spring Data JPA/Hibernate, and Spring JDBC. Target: within a few percent of hand-written JDBC. Reported with the methodology in performance.md.
