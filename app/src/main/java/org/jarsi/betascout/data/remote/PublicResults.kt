package org.jarsi.betascout.data.remote

import kotlinx.serialization.json.*
import org.jarsi.betascout.domain.isPackageName
import org.jsoup.Jsoup

internal data class PlayHit(val pkg: String, val title: String, val developer: String?)
internal enum class Trouble { BLOCKED, UNKNOWN_LAYOUT, OFFLINE, UNAVAILABLE, PAUSED }
internal data class PlayPage(val hits: List<PlayHit> = emptyList(), val trouble: Trouble? = null)

internal object PublicResults {
    private val service = Regex("""['"](ds:\d+)['"]\s*:\s*\{\s*id\s*:\s*['"]lGYRle['"]""")
    private val callback = Regex("""AF_initDataCallback\s*\(\s*\{\s*key\s*:\s*['"](ds:\d+)['"]""")
    private val start = Regex("""\bdata\s*:\s*(?=\[)""")
    private val unknown = PlayPage(trouble = Trouble.UNKNOWN_LAYOUT)

    fun parse(text: String): PlayPage {
        val document = Jsoup.parse(text)
        if (document.select("form[action]").any {
                val url = it.attr("action")
                url.startsWith("https://consent.google.") || url.startsWith("https://accounts.google.") ||
                    url.contains("/sorry/")
            }) return PlayPage(trouble = Trouble.BLOCKED)
        val scripts = document.select("script").map { it.data() }
        val key = scripts.asSequence().flatMap { service.findAll(it) }.singleOrNull()?.groupValues?.get(1)
            ?: return unknown
        val (script, after) = scripts.asSequence().flatMap { s ->
            callback.findAll(s).filter { it.groupValues[1] == key }.map { s to it.range.last + 1 }
        }.singleOrNull() ?: return unknown
        val offset = start.find(script, after)?.range?.last?.plus(1) ?: return unknown
        if (offset - after > 1024 || ')' in script.substring(after, offset)) return unknown
        val json = array(script, offset) ?: return unknown
        val root = try { Json.parseToJsonElement(json) } catch (_: IllegalArgumentException) { return unknown }
        val sections = root.at(0, 1) as? JsonArray ?: return unknown
        val results = linkedMapOf<String, PlayHit>()
        var candidates = false
        fun add(id: String?, name: String?, developer: String?) {
            candidates = true
            if (id == null || !isPackageName(id) || name == null) return
            results.putIfAbsent(id, PlayHit(id, name, developer))
        }
        for (section in sections) {
            val card = section.at(23, 16)
            if (card != null) {
                val primary = (card.at(3) as? JsonObject)?.get("12")?.text(0, 0)
                val alternate = card.text(11, 0, 0)
                if (primary != null && alternate != null && primary != alternate) return unknown
                add(primary ?: alternate, card.text(2, 0, 0), card.text(2, 68, 0))
            }
            val list = section.at(22, 0) as? JsonArray ?: continue
            for (row in list) {
                if (results.size >= 20) break
                add(row.text(0, 0, 0), row.text(0, 3), row.text(0, 14))
            }
            if (results.size >= 20) break
        }
        if (results.isNotEmpty()) return PlayPage(results.values.toList())
        return if (!candidates && root.noResults(sections)) PlayPage() else unknown
    }

    // Play localizes both messages. Require the query notice, the suggestion
    // introduction and the empty listing metadata together.
    private fun JsonElement.noResults(sections: JsonArray): Boolean {
        if ((at(0, 3) as? JsonArray)?.isEmpty() != true || at(0, 4) != JsonPrimitive(0)) return false
        val notices = sections.mapNotNull { it.at(25, 0) }.singleOrNull() as? JsonArray ?: return false
        if (notices.size != 2 || notices.at(0, 2) != JsonPrimitive(1) ||
            notices.at(1, 2) != JsonPrimitive(2) || notices.text(1, 0, 1) == null) return false
        val message = notices.text(0, 0, 1) ?: return false
        return message.substringAfter("<b>", "").substringBefore("</b>", "").isNotBlank()
    }

    private fun JsonElement.at(vararg path: Int): JsonElement? {
        var node = this
        for (i in path) node = (node as? JsonArray)?.getOrNull(i) ?: return null
        return node.takeUnless { it is JsonNull }
    }

    private fun JsonElement.text(vararg path: Int) =
        (at(*path) as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
            ?.takeIf { it.isNotEmpty() && it.length <= 512 }

    // Only the JSON value is data. Never execute the enclosing script.
    private fun array(script: String, offset: Int): String? {
        var quoted = false
        var escaped = false
        var depth = 0
        for (i in offset until script.length) {
            val c = script[i]
            when {
                escaped -> escaped = false
                quoted && c == '\\' -> escaped = true
                c == '"' -> quoted = !quoted
                quoted -> continue
                c == '[' || c == '{' -> if (++depth > 32) return null
                c == ']' || c == '}' -> if (--depth == 0) return script.substring(offset, i + 1)
            }
        }
        return null
    }
}
