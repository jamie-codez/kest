package io.kest.orm

/**
 * A TypeORM-style operator, used as a value in a `where` map:
 * ```
 * users.findBy(mapOf("age" to MoreThan(18), "status" to In(listOf("active", "trial")), "email" to Not(Like("%@spam.test"))))
 * ```
 * Each operator compiles to the same conditions as the typed `Where` DSL, so it behaves the same on SQL and MongoDB. Values are bound as
 * parameters, never written into the query text.
 */
class FindOperator internal constructor(internal val build: (property: String, args: MutableList<Any?>) -> Condition)

/** `property > value` (TypeORM `MoreThan`). */
fun MoreThan(value: Any): FindOperator = compare(Op.GT, value)
/** `property >= value` (TypeORM `MoreThanOrEqual`). */
fun MoreThanOrEqual(value: Any): FindOperator = compare(Op.GE, value)
/** `property < value` (TypeORM `LessThan`). */
fun LessThan(value: Any): FindOperator = compare(Op.LT, value)
/** `property <= value` (TypeORM `LessThanOrEqual`). */
fun LessThanOrEqual(value: Any): FindOperator = compare(Op.LE, value)
/** `property = value`, or `IS NULL` for `null` (TypeORM `Equal`). A plain value in a map means the same thing. */
fun Equal(value: Any?): FindOperator = FindOperator { property, args ->
    if (value == null) Cmp(property, Op.IS_NULL) else { args += value; Cmp(property, Op.EQ, args.size - 1) }
}
/** `property LIKE pattern`, case-sensitive, with your own `%` and `_` (TypeORM `Like`). */
fun Like(pattern: String): FindOperator = compare(Op.LIKE, pattern)
/** `property IN (values)`. An empty list matches nothing (TypeORM `In`). */
fun In(values: Collection<Any?>): FindOperator = FindOperator { property, args ->
    args.add(values.toList()); Cmp(property, Op.IN, args.size - 1)
}
/** `property IS NULL` (TypeORM `IsNull`). */
fun IsNull(): FindOperator = FindOperator { property, _ -> Cmp(property, Op.IS_NULL) }
/** `property BETWEEN low AND high`, both ends included (TypeORM `Between`). */
fun Between(low: Any, high: Any): FindOperator = FindOperator { property, args ->
    args += low; args += high; Cmp(property, Op.BETWEEN, args.size - 2)
}
/**
 * The negation of a value or of another operator (TypeORM `Not`): `Not("x")` is `<> 'x'`, `Not(null)` is `IS NOT NULL`, and `Not(Like("a%"))`
 * is `NOT LIKE 'a%'`.
 */
fun Not(value: Any?): FindOperator = FindOperator { property, args ->
    when {
        value is FindOperator -> negate(value.build(property, args))
        value == null -> Cmp(property, Op.IS_NOT_NULL)
        else -> { args += value; Cmp(property, Op.NE, args.size - 1) }
    }
}

private fun compare(op: Op, value: Any): FindOperator = FindOperator { property, args -> args += value; Cmp(property, op, args.size - 1) }

// The class `Not` is the condition node; this keeps the two apart where both are in scope.
private fun negate(c: Condition): Condition = io.kest.orm.Not(c)
