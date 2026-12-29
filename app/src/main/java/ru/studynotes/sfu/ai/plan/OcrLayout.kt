package ru.studynotes.sfu.ai.plan

import org.json.JSONArray
import org.json.JSONObject

/**
 * Logical layout is an optional, bounded transform of a newly read page.
 * The model proposes joins with literal adjacent line anchors; only locally validated
 * joins affect whitespace (or remove a physical word-wrap hyphen). No database reads
 * or writes, no cross-page joins, no formula rewriting.
 */
internal object OcrLayout {
    data class Join(val after: Int, val kind: String, val left: String, val right: String)
    data class Reading(val text: String, val joins: List<Join> = emptyList())
    data class Formatted(val text: String, val joins: Int = 0, val words: Int = 0, val formulas: Int = 0)

    private val kinds = setOf("space", "word", "hyphen", "formula")
    private val listStart = Regex("""^(?:\d+(?:\.\d+)*[.)]|[А-Яа-яЁёA-Za-z]\)|[•●▪◦])(?:\s|$)""")
    private val proseBullet = Regex("""^[-+*–—]\s+[А-Яа-яЁё]{2,}""")
    private val heading = Regex("""^(?:Опыт\s+\d|Лабораторная работа|Цель работы|Вывод\s*:|Дано\s*:|Решение\s*:|Ответ\s*:|Задача\s+\d|Пример\s+\d)""", RegexOption.IGNORE_CASE)
    private val diagram = Regex("""[|│┃┌┐└┘├┤┬┴┼─═╔╗╚╝\\↗↘↖↙]|\S[ \t]{2,}\S""")
    private val russianTail = Regex("""[А-Яа-яЁё]+[-‐\u00AD]$""")
    private val russianHead = Regex("""^[а-яё]""")
    private val formulaSign = "+-−*×·⋅/÷=→←↔⇄⇌"
    private val formulaCore = Regex("""[=→←↔⇄⇌]|[∫∑√]""")
    private val russianWords = Regex("""[А-Яа-яЁё]{2,}""")

    /** Accept the new JSON envelope; a plain-text answer from an older model is usable
     * without formatting. A broken envelope is not a transcription and must not be saved.
     */
    fun readPrimary(answer: String): Reading? {
        val raw = answer.trim()
        if (raw.isBlank()) return null
        val candidate = if (raw.startsWith("```json") && raw.endsWith("```"))
            raw.removePrefix("```json").removeSuffix("```").trim()
        else if (raw.startsWith("```") && raw.endsWith("```"))
            raw.removePrefix("```").removeSuffix("```").trim()
        else raw
        val root = runCatching { JSONObject(candidate) }.getOrNull()
        if (root == null) {
            if (candidate.startsWith("{\"") || candidate.startsWith("{\n\"") ||
                candidate.startsWith("{") && (candidate.contains("\"text\"") || candidate.contains("\"joins\""))) return null
            return Reading(candidate)
        }
        val text = root.opt("text") as? String ?: return null
        if (text.isBlank() || text.length > 300_000 || '\r' in text) return null
        return Reading(text, parseJoins(text, root.optJSONArray("joins")).orEmpty())
    }

    /**
     * The anchors are literal, short text at the end/start of two adjacent physical
     * lines (ignoring edge indentation). An ambiguous or conflicting proposal is ignored.
     * Null means absent/invalid collection; an empty valid array explicitly preserves all breaks.
     */
    fun parseJoins(page: String, entries: JSONArray?): List<Join>? {
        if (entries == null || entries.length() > 1000) return null
        val lines = page.split('\n')
        val found = mutableMapOf<Int, Join>()
        val conflicts = mutableSetOf<Int>()
        for (i in 0 until entries.length()) {
            val item = entries.optJSONObject(i) ?: continue
            val left = item.opt("left") as? String ?: continue
            val right = item.opt("right") as? String ?: continue
            val kind = item.optString("kind")
            if (kind !in kinds || left.isBlank() || right.isBlank() ||
                left.length > 80 || right.length > 80 ||
                left.any { it.isISOControl() } || right.any { it.isISOControl() } ||
                left != left.trim() || right != right.trim()) continue
            val matches = (1 until lines.size).filter { after ->
                lines[after - 1].trimEnd().endsWith(left) && lines[after].trimStart().startsWith(right)
            }
            if (matches.size != 1) continue
            val after = matches.single()
            if (after in conflicts) continue
            if (found.containsKey(after)) {
                found.remove(after)
                conflicts.add(after)
                continue
            }
            found[after] = Join(after, kind, left, right)
        }
        return found.values.sortedBy { it.after }
    }

    private fun standaloneFormula(line: String): Boolean =
        formulaCore.containsMatchIn(line) && russianWords.findAll(line).take(2).count() < 2

    private fun allowed(join: Join, left: String, right: String): Boolean {
        if (left.isBlank() || right.isBlank() || !left.endsWith(join.left) || !right.startsWith(join.right)) return false
        // Explicit paragraphs, headings, lists, annotations and two-dimensional drawings.
        if (listStart.containsMatchIn(right) || heading.containsMatchIn(right) ||
            diagram.containsMatchIn(left) || diagram.containsMatchIn(right) ||
            left.contains("[зачёркнуто:", ignoreCase = true) || right.contains("[зачёркнуто:", ignoreCase = true) ||
            left.contains("[неразборчиво", ignoreCase = true) || right.contains("[неразборчиво", ignoreCase = true)) return false
        val edgeOperator = left.last() in formulaSign || right.first() in formulaSign
        return when (join.kind) {
            "space" -> !edgeOperator && !proseBullet.containsMatchIn(right) &&
                !standaloneFormula(left) && !standaloneFormula(right)
            "word", "hyphen" -> russianTail.containsMatchIn(left) && russianHead.containsMatchIn(right) &&
                !standaloneFormula(left) && !standaloneFormula(right)
            "formula" -> edgeOperator && !proseBullet.containsMatchIn(right) &&
                // Two adjacent signs can be meaningful (e.g. subtract a negative).
                // Never delete or reinterpret a written operator.
                !(left.last() in formulaSign && right.first() in formulaSign)
            else -> false
        }
    }

    fun format(page: String, joins: List<Join>): Formatted {
        if (joins.isEmpty()) return Formatted(page)
        val lines = page.split('\n')
        val byLine = joins.groupBy { it.after }
        val result = StringBuilder(lines.first())
        var count = 0
        var words = 0
        var formulas = 0
        for (i in 1 until lines.size) {
            val left = lines[i - 1].trimEnd()
            val right = lines[i].trimStart()
            val join = byLine[i]?.singleOrNull()
            if (join == null || !allowed(join, left, right)) {
                result.append('\n').append(lines[i])
                continue
            }
            while (result.isNotEmpty() && result.last() != '\n' && result.last().isWhitespace()) result.setLength(result.length - 1)
            when (join.kind) {
                "word" -> { result.setLength(result.length - 1); words++ }
                "hyphen" -> { words++ }
                "formula" -> { result.append(' '); formulas++ }
                else -> result.append(' ')
            }
            result.append(right)
            count++
        }
        return Formatted(result.toString(), count, words, formulas)
    }
}
