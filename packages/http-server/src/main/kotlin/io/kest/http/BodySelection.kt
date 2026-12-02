package io.kest.http

/**
 * Picks one part of a decoded JSON body for `@Body("path")`.
 *
 * - `"email"` is the property `email`.
 * - `"user.address.city"` is a property inside a property inside a property.
 * - `"items.0.name"` counts a list: `0` is the first item.
 *
 * A key that contains dots (`{"a.b": 1}`) is matched as a whole first, so existing bodies keep working. A step that does not exist
 * gives `null`; the caller decides whether that is a 400 (required) or a `null` value (nullable).
 */
object BodySelection {
    fun select(root: Any?, path: String): Any? {
        if (root is Map<*, *> && root.containsKey(path)) return root[path]
        var current: Any? = root
        for (segment in path.split('.')) {
            current = when (current) {
                is Map<*, *> -> current[segment]
                is List<*> -> segment.toIntOrNull()?.let { current.getOrNull(it) }
                else -> null
            } ?: return null
        }
        return current
    }
}
