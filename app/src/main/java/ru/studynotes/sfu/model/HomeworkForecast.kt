package ru.studynotes.sfu.model

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import java.util.Locale

object HomeworkForecast {
    private fun norm(s: String) = s.trim().lowercase(Locale.ROOT).replace('ё', 'е').replace(Regex("\\s+"), " ")

    // Require three consecutive observations (two equal intervals).
    // Only weekly or fortnightly patterns are supported; never infer a deadline.
    fun predict(h: Homework, archive: List<Lesson>, today: LocalDate): LocalDate? {
        if (h.completed || h.bindingMode != HomeworkBindingMode.NEXT_LESSON ||
            h.targetLessonId != null || h.dueDate != null) return null
        val kind = h.sourceKind ?: return null
        val start = h.sourceStart ?: return null
        val dates = archive.asSequence()
            .filter { norm(it.subject) == norm(h.subject) && norm(it.kind) == norm(kind) }
            .filter { !it.date.isAfter(h.assignedDate) && it.start == start }
            .map { it.date }.distinct().sorted().toList()
        if (dates.size < 3 || dates.last() != h.assignedDate) return null
        val last = dates.takeLast(3)
        val interval = ChronoUnit.DAYS.between(last[0], last[1])
        if (interval !in listOf(7L, 14L) || ChronoUnit.DAYS.between(last[1], last[2]) != interval) return null
        val candidate = h.assignedDate.plusDays(interval)
        if (candidate.isBefore(today)) return null
        // Do not predict a missing class inside the already published schedule.
        if (archive.any { !it.date.isBefore(candidate) }) return null
        return candidate
    }
}
