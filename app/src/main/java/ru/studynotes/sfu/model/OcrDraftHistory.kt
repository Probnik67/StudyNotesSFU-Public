package ru.studynotes.sfu.model

import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer
import java.time.LocalDateTime
import java.util.Locale
import java.util.UUID
import kotlin.math.max
import kotlin.math.min

/** The history is device-local. Photos are referenced, never duplicated. */
data class OcrDraftVersion(
    val id: String = UUID.randomUUID().toString(),
    val savedAt: String = LocalDateTime.now().toString(),
    val kind: String = "previous",
    val text: String,
    val imagePaths: List<String>,
    val uncertainRanges: List<UncertainRange>,
    val pageLinks: List<PageLink>,
    val sourceAnchors: List<SourceAnchor>,
    val ocrMode: String,
    val scientificVerification: ScientificVerification?,
    val diagnostics: OcrDiagnostics?,
    val warnings: List<String> = emptyList()
) {
    companion object {
        const val MAX_HISTORY = 6

        fun snapshot(note: Note): OcrDraftVersion = OcrDraftVersion(
            text = note.draftText, imagePaths = note.imagePaths,
            uncertainRanges = note.uncertainRanges, pageLinks = note.pageLinks,
            sourceAnchors = note.sourceAnchors, ocrMode = note.ocrMode,
            scientificVerification = note.scientificVerification, diagnostics = note.ocrDiagnostics
        )

        fun prepend(history: List<OcrDraftVersion>, entry: OcrDraftVersion): List<OcrDraftVersion> =
            (listOf(entry) + history.filterNot {
                it.id == entry.id || (it.text == entry.text && it.imagePaths == entry.imagePaths)
            }).take(MAX_HISTORY)
    }
}

object OcrDraftHistoryCodec {
    fun encode(entries: List<OcrDraftVersion>): JSONArray = JSONArray().apply {
        entries.take(OcrDraftVersion.MAX_HISTORY).forEach { v ->
            put(JSONObject().apply {
                put("id", v.id); put("savedAt", v.savedAt); put("kind", v.kind)
                put("text", v.text); put("images", JSONArray(v.imagePaths)); put("ocrMode", v.ocrMode)
                put("warnings", JSONArray(v.warnings))
                v.diagnostics?.let { put("diagnostics", it.toJson()) }
                v.scientificVerification?.let { put("science", ScientificVerificationCodec.toJson(it)) }
                put("uncertain", JSONArray().apply {
                    v.uncertainRanges.forEach { put(JSONObject().put("start", it.start).put("end", it.end)) }
                })
                put("links", JSONArray().apply {
                    v.pageLinks.forEach { put(JSONObject().put("path", it.imagePath).put("start", it.textStart).put("end", it.textEnd)) }
                })
                put("anchors", JSONArray().apply {
                    v.sourceAnchors.forEach { put(JSONObject().put("path", it.imagePath).put("start", it.textStart)
                        .put("end", it.textEnd).put("top", it.yTop).put("bottom", it.yBottom)) }
                })
            })
        }
    }

    fun decode(array: JSONArray?): List<OcrDraftVersion> {
        if (array == null) return emptyList()
        return (0 until min(array.length(), OcrDraftVersion.MAX_HISTORY)).mapNotNull { i ->
            runCatching {
                val o = array.getJSONObject(i)
                val text = o.getString("text")
                val id = o.getString("id")
                require(text.isNotBlank() && id.isNotBlank())
                fun strings(name: String): List<String> {
                    val arr = o.optJSONArray(name) ?: JSONArray()
                    return List(arr.length()) { arr.getString(it) }
                }
                fun objects(name: String): List<JSONObject> {
                    val arr = o.optJSONArray(name) ?: JSONArray()
                    return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
                }
                val paths = strings("images")
                val uncertain = objects("uncertain").mapNotNull {
                    val start = it.optInt("start", -1)
                    val end = it.optInt("end", -1)
                    if (start >= 0 && end > start && end <= text.length) UncertainRange(start,end) else null
                }
                val links = objects("links").mapNotNull {
                    val start = it.optInt("start", -1)
                    val end = it.optInt("end", -1)
                    val path = it.optString("path")
                    if (path in paths && start >= 0 && end >= start && end <= text.length) PageLink(path,start,end) else null
                }
                val anchors = objects("anchors").mapNotNull {
                    val start = it.optInt("start", -1)
                    val end = it.optInt("end", -1)
                    val path = it.optString("path")
                    val top = it.optInt("top",-1)
                    val bottom = it.optInt("bottom",-1)
                    if (path in paths && start >= 0 && end > start && end <= text.length && top >= 0 && bottom > top && bottom <= 1000)
                        SourceAnchor(path,start,end,top,bottom) else null
                }
                OcrDraftVersion(id, o.optString("savedAt"), o.optString("kind", "previous"),
                    text, paths, uncertain, links, anchors, o.optString("ocrMode"),
                    ScientificVerificationCodec.fromStorage(o.optJSONObject("science"),text,paths),
                    OcrDiagnostics.fromJson(o.optJSONObject("diagnostics")), strings("warnings").take(8))
            }.getOrNull()
        }
    }
}

enum class OcrReplacementOutcome { APPLIED, HELD_FOR_REVIEW, REJECTED }

/** A local heuristic; an earlier version can also be wrong. Never auto-merge it. */
object OcrCoverageComparison {
    private val arrow = Regex("⇄|⇌|↔|⟷|⟶|⇒|->|=>|→")
    private val equation = Regex("[→⇄⇌↔⟷⟶⇒=]|->")

    private fun key(value: String): String = arrow.replace(
        Normalizer.normalize(value, Normalizer.Form.NFKC).lowercase(Locale.ROOT).replace('ё','е'), "→"
    ).filter { it.isLetterOrDigit() || it in "→=+-" }

    private fun similar(a: String, b: String, threshold: Double): Boolean {
        if (a == b || (a.length >= 8 && a in b)) return true
        if (a.isEmpty() || b.isEmpty() || max(a.length,b.length) > 500) return false
        if (min(a.length,b.length).toDouble() / max(a.length,b.length) < threshold) return false
        val budget = ((1.0 - threshold) * max(a.length,b.length)).toInt()
        if (kotlin.math.abs(a.length-b.length) > budget) return false
        var prev = IntArray(b.length+1) { it }
        var cur = IntArray(b.length+1)
        for (i in a.indices) {
            cur[0]=i+1
            var best=cur[0]
            for (j in b.indices) {
                cur[j+1] = min(min(cur[j]+1,prev[j+1]+1),prev[j]+(if (a[i]==b[j]) 0 else 1))
                best=min(best,cur[j+1])
            }
            if (best>budget) return false
            val tmp=prev; prev=cur; cur=tmp
        }
        return prev[b.length]<=budget
    }

    private val proseWords = Regex("[\\p{L}]+")
    /**
     * A changed word in otherwise intact prose is not proof of an omission.
     * Require an equal word count, at least three unchanged words, and no
     * numbers/equation markers. Never exempt a missing equation or a shortened line.
     */
    private fun singleWordChange(old: String, new: String): Boolean {
        if (equation.containsMatchIn(old) || equation.containsMatchIn(new) ||
            old.any { it.isDigit() } || new.any { it.isDigit() } ||
            new.contains("[неразборчиво]", ignoreCase = true)) return false
        val a = proseWords.findAll(old.lowercase(Locale.ROOT).replace('ё','е')).map { it.value }.toList()
        val b = proseWords.findAll(new.lowercase(Locale.ROOT).replace('ё','е')).map { it.value }.toList()
        if (a.size < 4 || a.size != b.size || key(new).length < key(old).length * .85) return false
        val changed = a.indices.filter { a[it] != b[it] }
        return changed.size == 1 && b[changed.first()].length >= 3 &&
            b[changed.first()].length >= a[changed.first()].length * .55
    }

    private fun logicalLines(text: String): List<String> {
        val lines = mutableListOf<String>()
        val tail = Regex("[А-Яа-яЁё]-$")
        val head = Regex("^[а-яё]")
        text.lineSequence().forEach { raw ->
            val line = raw.trim()
            val prev = lines.lastOrNull()
            if (line.isBlank()) return@forEach
            if (prev != null && tail.containsMatchIn(prev) && head.containsMatchIn(line) &&
                !equation.containsMatchIn(prev) && !equation.containsMatchIn(line) &&
                prev.none { it.isDigit() } && line.none { it.isDigit() }) {
                lines[lines.lastIndex] = prev.dropLast(1) + line
            } else lines.add(line)
        }
        return lines
    }

    fun warnings(previous: String, candidate: String): List<String> {
        if (previous.isBlank() || previous == candidate) return emptyList()
        val oldLines = logicalLines(previous)
        val newLines = logicalLines(candidate)
        val windows = buildSet {
            for (i in newLines.indices) for (n in 1..3)
                if (i+n <= newLines.size) add(newLines.subList(i,i+n).joinToString(" "))
        }
        val keys = windows.map(::key).filter { it.isNotEmpty() }.distinct()
        val formulaKeys = keys.filter { '→' in it || '=' in it }
        fun seen(k: String, options: List<String>, threshold: Double): Boolean =
            options.any { similar(k,it,threshold) }
        val alerts = mutableListOf<String>()
        val priorChars = previous.count { !it.isWhitespace() }
        val newChars = candidate.count { !it.isWhitespace() }
        if (priorChars >= 100 && newChars < priorChars * .80)
            alerts += "Новый текст существенно короче предыдущего."
        val used = mutableSetOf<String>()
        oldLines.forEach { line ->
            val k = key(line)
            if (alerts.size >= 7 || !used.add(k)) return@forEach
            if (equation.containsMatchIn(line) && line.count { it.isLetterOrDigit() } >= 4) {
                if (!seen(k,formulaKeys,.72)) alerts += "Возможная потеря формулы: ${line.take(160)}"
            } else if (k.length >= 18 && !seen(k,keys,.76) &&
                !windows.any { singleWordChange(line,it) }) {
                alerts += "Возможно пропущено: ${line.take(160)}"
            }
        }
        val last = oldLines.lastOrNull()
        if (last != null && key(last).length >= 12 && !seen(key(last),keys,.74) &&
            !windows.any { singleWordChange(last,it) } && alerts.none { it.endsWith(last.take(160)) }) alerts += "Проверь окончание конспекта: ${last.take(160)}"
        return alerts.take(8)
    }
}
