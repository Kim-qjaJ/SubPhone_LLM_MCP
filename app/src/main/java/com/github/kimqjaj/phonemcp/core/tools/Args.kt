package com.github.kimqjaj.phonemcp.core.tools

import com.github.kimqjaj.phonemcp.core.mcp.ToolException
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull

/**
 * Typed, forgiving access to tool arguments. Numbers given as strings ("120") or
 * whole floats (120.0) are accepted, because models sometimes send them.
 * Every failure is a [ToolException] whose message names the argument.
 */
class Args(private val obj: JsonObject) {

    fun has(name: String) = obj[name] != null && obj[name] != JsonNull

    private fun prim(name: String): JsonPrimitive? {
        val v = obj[name] ?: return null
        if (v == JsonNull) return null
        return v as? JsonPrimitive ?: throw ToolException("Argument '$name' must be a scalar value")
    }

    fun intOrNull(name: String, min: Int = Int.MIN_VALUE, max: Int = Int.MAX_VALUE): Int? {
        val p = prim(name) ?: return null
        val d = p.doubleOrNull ?: p.content.trim().toDoubleOrNull()
            ?: throw ToolException("Argument '$name' must be an integer, got '${p.content.take(30)}'")
        if (d.isNaN() || d != Math.floor(d)) throw ToolException("Argument '$name' must be an integer, got ${p.content.take(30)}")
        if (d < min || d > max) throw ToolException("Argument '$name' must be between $min and $max, got ${d.toLong()}")
        return d.toInt()
    }

    fun int(name: String, default: Int, min: Int = Int.MIN_VALUE, max: Int = Int.MAX_VALUE): Int =
        intOrNull(name, min, max) ?: default

    fun requireInt(name: String, min: Int = Int.MIN_VALUE, max: Int = Int.MAX_VALUE): Int =
        intOrNull(name, min, max) ?: throw ToolException("Argument '$name' is required")

    fun stringOrNull(name: String): String? {
        val p = prim(name) ?: return null
        return p.content
    }

    fun requireString(name: String, allowEmpty: Boolean = false): String {
        val s = stringOrNull(name) ?: throw ToolException("Argument '$name' is required")
        if (!allowEmpty && s.isBlank()) throw ToolException("Argument '$name' must not be empty")
        return s
    }

    fun bool(name: String, default: Boolean): Boolean {
        val p = prim(name) ?: return default
        return p.booleanOrNull ?: when (p.content.trim().lowercase()) {
            "true", "1", "yes" -> true
            "false", "0", "no" -> false
            else -> throw ToolException("Argument '$name' must be true or false")
        }
    }

    fun <T> enum(name: String, values: Map<String, T>, default: T? = null): T {
        val s = stringOrNull(name)?.trim()?.lowercase()
            ?: return default ?: throw ToolException("Argument '$name' is required (one of: ${values.keys.joinToString()})")
        return values[s] ?: throw ToolException("Argument '$name' must be one of: ${values.keys.joinToString()}; got '$s'")
    }

    /** Either `id`, or both `x` and `y`. */
    fun target(): Target {
        val id = intOrNull("id", min = 1)
        val x = intOrNull("x", min = 0)
        val y = intOrNull("y", min = 0)
        return when {
            id != null && (x != null || y != null) -> throw ToolException("Give either 'id' or 'x' and 'y', not both")
            id != null -> Target.Node(id)
            x != null && y != null -> Target.Point(x, y)
            x != null || y != null -> throw ToolException("Both 'x' and 'y' are required when tapping by coordinates")
            else -> throw ToolException("Give 'id' (from get_screen) or 'x' and 'y' (screen pixels)")
        }
    }
}

sealed interface Target {
    data class Node(val id: Int) : Target
    data class Point(val x: Int, val y: Int) : Target
}
