package org.jarsi.betascout.data.betadb

import kotlinx.serialization.json.*
import org.jarsi.betascout.domain.BetaProgramInfo
import org.jarsi.betascout.domain.isPackageName
import org.jarsi.betascout.domain.BetaSource

data class CatalogDetails(
    val addedDay: Long? = null,
    val reports: Long? = null,
    val developer: String? = null,
    val verifiedDay: Long? = null,
    val free: Boolean? = null,
)

object SlimCatalog {
    fun parse(text: String, source: BetaSource): ParsedCatalog? = try {
        decode(text, source)
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun decode(text: String, source: BetaSource): ParsedCatalog? {
        // Bound nesting before materializing unknown future columns.
        var depth = 0
        var quoted = false
        var escaped = false
        for (c in text) {
            when {
                escaped -> escaped = false
                quoted && c == '\\' -> escaped = true
                c == '"' -> quoted = !quoted
                quoted -> continue
                c == '[' || c == '{' -> if (++depth > 32) return null
                c == ']' || c == '}' -> depth--
            }
        }
        val root = Json.parseToJsonElement(text) as? JsonObject ?: return null
        if (root["version"].number() != 3L) return null
        val time = root["generatedAt"].number() ?: return null
        val columns = root["columns"] as? JsonArray ?: return null
        val positions = mutableMapOf<String, Int>()
        columns.forEachIndexed { index, value ->
            val column = value.text() ?: return null
            if (positions.put(column, index) != null) return null
        }
        if ("packageName" !in positions) return null
        val rows = root["programs"] as? JsonArray ?: return null
        if (rows.size > 25_000) return null
        val programs = mutableListOf<BetaProgramInfo>()
        val extra = mutableMapOf<String, CatalogDetails>()
        for (element in rows) {
            val row = element as? JsonArray ?: continue
            fun cell(name: String) = positions[name]?.let(row::getOrNull)
            val pkg = cell("packageName").text()?.takeIf(::isPackageName) ?: continue
            if (pkg in extra) continue
            programs += BetaProgramInfo(pkg, cell("name").text() ?: pkg, source = source)
            extra[pkg] = CatalogDetails(
                cell("addedDay").number(), cell("reports").number(), cell("developer").text(),
                cell("verifiedDay").number(), (cell("free") as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull,
            )
        }
        return ParsedCatalog(programs, time, extra).takeIf { programs.isNotEmpty() }
    }

    private fun JsonElement?.text() = (this as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
    private fun JsonElement?.number() = (this as? JsonPrimitive)?.takeUnless { it.isString }?.content
        ?.toLongOrNull()?.takeIf { it >= 0 }
}
