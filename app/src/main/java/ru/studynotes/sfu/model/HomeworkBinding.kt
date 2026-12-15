package ru.studynotes.sfu.model

import java.time.LocalDateTime
import java.util.Locale

/**
 * Matching is scoped to the original subgroup by the caller.
 * A missing or failed snapshot must never be treated as cancellation.
 */
object HomeworkBinding {
    private fun normalized(value: String): String =
        value.trim().lowercase(Locale.ROOT).replace('ё', 'е')
            .replace(Regex("\\s+"), " ")

    fun nextLesson(
        source: Lesson,
        subgroupSchedule: List<Lesson>
    ): Lesson? {
        val after = LocalDateTime.of(source.date, source.start)
        return subgroupSchedule.asSequence()
            .filter { it.id != source.id }
            .filter { normalized(it.subject) == normalized(source.subject) }
            .filter { normalized(it.kind) == normalized(source.kind) }
            .filter { LocalDateTime.of(it.date, it.start).isAfter(after) }
            .sortedWith(compareBy<Lesson> { it.date }.thenBy { it.start }.thenBy { it.id })
            .firstOrNull()
    }
}
