package ru.studynotes.sfu.model

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

data class ScientificSource(val title: String, val url: String)

/** Coordinates are UTF-16, use a half-open range, and refer to the current draft. */
data class ScientificVerification(
    val status: String,
    val imagePath: String,
    val textStart: Int,
    val textEnd: Int,
    val excerpt: String,
    val sources: List<ScientificSource>,
    val active: Boolean = true
) {
    fun matches(text: String): Boolean =
        active && textStart >= 0 && textStart < textEnd && textEnd <= text.length &&
            text.substring(textStart, textEnd) == excerpt

    /** Do not silently attribute a modified fragment to the previous source. */
    fun afterEdit(old: String, new: String): ScientificVerification {
        if (!matches(old)) return copy(active = false)
        if (old == new) return this
        var prefix = 0
        val common = minOf(old.length, new.length)
        while (prefix < common && old[prefix] == new[prefix]) prefix++
        var suffix = 0
        while (suffix < common - prefix && old[old.length - 1 - suffix] == new[new.length - 1 - suffix]) suffix++
        val oldEnd = old.length - suffix
        val delta = new.length - old.length
        val mapped = when {
            textEnd <= prefix -> this
            textStart >= oldEnd -> copy(textStart = textStart + delta, textEnd = textEnd + delta)
            else -> copy(active = false)
        }
        return if (mapped.matches(new)) mapped else mapped.copy(active = false)
    }
}

object ScientificVerificationCodec {
    private val statuses = setOf("applied", "confirmed_existing", "unresolved", "review_failed")

    fun isSafeHttps(url: String): Boolean = runCatching {
        val uri = URI(url)
        url.length in 1..2048 && uri.scheme.equals("https", ignoreCase = true) &&
            !uri.host.isNullOrBlank() && uri.userInfo == null && (uri.port == -1 || uri.port == 443)
    }.getOrDefault(false)

    private fun sources(json: JSONArray?): List<ScientificSource> {
        if (json == null) return emptyList()
        return (0 until minOf(json.length(), 3)).mapNotNull { i ->
            val item = json.optJSONObject(i) ?: return@mapNotNull null
            val url = item.optString("url")
            if (!isSafeHttps(url)) return@mapNotNull null
            val title = item.optString("title").take(200).ifBlank { url }
            ScientificSource(title, url)
        }.distinctBy { it.url }
    }

    /** Decode an optional server field, not part of the text; bad metadata never discards the draft. */
    fun fromBackend(root: JSONObject, imagePaths: List<String>, rawText: String, displayText: String,
                    mapUtf16: (Int) -> Int): ScientificVerification? = runCatching {
        val meta = root.optJSONObject("scientificVerification") ?: return@runCatching null
        val status = meta.optString("status")
        if (status !in statuses) return@runCatching null
        val sources = sources(meta.optJSONArray("sources"))
        if (sources.isEmpty()) return@runCatching null
        val index = meta.optInt("pageIndex", -1)
        val imagePath = imagePaths.getOrNull(index) ?: return@runCatching null
        val links = root.optJSONArray("pageLinks") ?: return@runCatching null
        val link = (0 until links.length()).mapNotNull { links.optJSONObject(it) }
            .singleOrNull { it.optInt("pageIndex", -1) == index } ?: return@runCatching null
        val pageStart = link.optInt("textStart", -1)
        val pageEnd = link.optInt("textEnd", -1)
        val localStart = meta.optInt("pageTextStart", -1)
        val localEnd = meta.optInt("pageTextEnd", -1)
        val count = rawText.codePointCount(0, rawText.length)
        if (pageStart < 0 || pageStart > count || pageEnd < pageStart || pageEnd >= count ||
            localStart < 0 || localEnd <= localStart || localEnd > pageEnd - pageStart + 1) return@runCatching null
        val start = mapUtf16(rawText.offsetByCodePoints(0, pageStart + localStart))
        val end = mapUtf16(rawText.offsetByCodePoints(0, pageStart + localEnd))
        if (start !in 0 until end || end > displayText.length) return@runCatching null
        ScientificVerification(status, imagePath, start, end, displayText.substring(start, end), sources)
    }.getOrNull()

    fun toJson(value: ScientificVerification): JSONObject = JSONObject()
        .put("status", value.status).put("imagePath", value.imagePath)
        .put("textStart", value.textStart).put("textEnd", value.textEnd)
        .put("excerpt", value.excerpt).put("active", value.active)
        .put("sources", JSONArray().apply {
            value.sources.forEach { put(JSONObject().put("title", it.title).put("url", it.url)) }
        })

    /** Optional metadata cannot break loading of an existing state file. */
    fun fromStorage(json: JSONObject?, draft: String, imagePaths: List<String>): ScientificVerification? = runCatching {
        if (json == null) return@runCatching null
        val status = json.optString("status")
        val sources = sources(json.optJSONArray("sources"))
        val path = json.optString("imagePath")
        val excerpt = json.optString("excerpt")
        if (status !in statuses || sources.isEmpty() || path !in imagePaths || excerpt.isBlank()) return@runCatching null
        val value = ScientificVerification(status, path, json.optInt("textStart", -1),
            json.optInt("textEnd", -1), excerpt, sources, json.optBoolean("active", true))
        if (value.matches(draft)) value else value.copy(active = false)
    }.getOrNull()
}

/** Incoming Python offsets count Unicode code points; Compose uses UTF-16. */
fun pythonOffsetToUtf16(text: String, offset: Int): Int? {
    if (offset < 0 || offset > text.codePointCount(0, text.length)) return null
    return text.offsetByCodePoints(0, offset)
}
