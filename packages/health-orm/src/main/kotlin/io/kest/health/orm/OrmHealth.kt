package io.kest.health.orm

import io.kest.health.HealthChecks
import io.kest.health.HealthIndicatorResult
import io.kest.orm.Orm
import io.kest.orm.mongo.MongoDatastore

/**
 * Terminus' `TypeOrmHealthIndicator`, `MongooseHealthIndicator` and friends: one indicator per connection, or one for the connections you name.
 * Each pings its database and reports the kind (`postgresql`, `mysql`, `mongodb`) and the round-trip time. A connection that is slow past [maxMillis] is reported down.
 * ```
 * useHealth("/health") { ormConnections(orm) }                      // every connection, as db:main, db:reports, db:events
 * useHealth("/health") { ormConnection(orm, "main", maxMillis = 200) }
 * ```
 */
fun HealthChecks.ormConnections(orm: Orm, maxMillis: Long = 2_000) = orm.connections.forEach { ormConnection(orm, it, maxMillis) }

fun HealthChecks.ormConnection(orm: Orm, name: String, maxMillis: Long = 2_000, key: String = "db:$name") {
    indicator { probe(orm, name, maxMillis).let { HealthIndicatorResult(key, it.up, it.details) } }
}

/** The result without registering anything, for custom endpoints and tests. */
fun probe(orm: Orm, name: String, maxMillis: Long = 2_000): HealthIndicatorResult {
    val store = try { orm.connection(name) } catch (e: Exception) { return HealthIndicatorResult("db:$name", false, mapOf("message" to (e.message ?: "unknown connection"))) }
    val kind = when {
        store is MongoDatastore -> "mongodb"
        store.javaClass.simpleName == "SqlDatastore" -> (store.javaClass.getMethod("getDialectName").invoke(store) as String)
        else -> store.javaClass.simpleName
    }
    val started = System.nanoTime()
    return try {
        store.ping()
        val ms = (System.nanoTime() - started) / 1_000_000
        if (ms > maxMillis) HealthIndicatorResult("db:$name", false, mapOf("kind" to kind, "responseMillis" to ms, "message" to "answered in $ms ms, slower than the $maxMillis ms limit"))
        else HealthIndicatorResult("db:$name", true, mapOf("kind" to kind, "responseMillis" to ms))
    } catch (e: Throwable) { HealthIndicatorResult("db:$name", false, mapOf("kind" to kind, "message" to (e.message ?: e.toString()))) }
}
