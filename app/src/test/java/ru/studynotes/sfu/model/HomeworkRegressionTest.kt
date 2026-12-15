package ru.studynotes.sfu.model

import org.junit.Test
import org.junit.Assert.*
import org.json.JSONObject
import java.time.*

class HomeworkRegressionTest {
    private val date = LocalDate.of(2026, 12, 15)
    private fun lesson(offset: Long, kind: String = "Практика", subject: String = "Химия", hour: Int = 10) =
        Lesson(id = "$offset-$kind-$subject-$hour", date = date.plusDays(offset), subject = subject,
            kind = kind, start = LocalTime.of(hour, 0), end = LocalTime.of(hour + 1, 0))
    private val source = lesson(0)
    private val pending = Homework(lessonId = source.id, subject = source.subject, assignedDate = date,
        dueDate = null, text = "Задание", bindingMode = HomeworkBindingMode.NEXT_LESSON,
        sourceSubgroup = 1, sourceKind = source.kind, sourceStart = source.start)
    @Test fun noPublishedLesson() { assertNull(HomeworkBinding.nextLesson(source, listOf(source, lesson(-7)))) }
    @Test fun nearestMatchingLesson() {
        assertEquals(lesson(14), HomeworkBinding.nextLesson(source, listOf(lesson(28), lesson(7, "Лекция"), lesson(14))))
    }
    @Test fun normalizedNames() {
        val next = lesson(7, " практика ", " ХИМИЯ ")
        assertEquals(next, HomeworkBinding.nextLesson(source, listOf(next)))
    }
    @Test fun sameDayLaterLesson() { assertEquals(lesson(0, hour = 12), HomeworkBinding.nextLesson(source, listOf(source, lesson(0, hour = 12)))) }
    @Test fun fortnightForecast() { assertEquals(date.plusDays(14), HomeworkForecast.predict(pending, listOf(lesson(-28), lesson(-14), source), date)) }
    @Test fun weeklyForecast() { assertEquals(date.plusDays(7), HomeworkForecast.predict(pending, listOf(lesson(-14), lesson(-7), source), date)) }
    @Test fun insufficientHistory() { assertNull(HomeworkForecast.predict(pending, listOf(lesson(-14), source), date)) }
    @Test fun irregularHistory() { assertNull(HomeworkForecast.predict(pending, listOf(lesson(-21), lesson(-14), source), date)) }
    @Test fun publishedHorizon() { assertNull(HomeworkForecast.predict(pending, listOf(lesson(-28), lesson(-14), source, lesson(15, "Лекция")), date)) }
    @Test fun completedAndManualNeverForecast() {
        val archive = listOf(lesson(-28), lesson(-14), source)
        assertNull(HomeworkForecast.predict(pending.copy(completed = true), archive, date))
        assertNull(HomeworkForecast.predict(pending.copy(bindingMode = HomeworkBindingMode.MANUAL), archive, date))
    }
    private fun legacy() = JSONObject().put("id", "old").put("lessonId", "old-lesson")
        .put("subject", "Химия").put("assignedDate", date.toString()).put("dueDate", date.plusDays(7).toString())
        .put("text", "Старое ДЗ").put("createdAt", "2026-12-15T10:00:00").put("completed", true).put("important", true)
    @Test fun legacyHomeworkPreserved() {
        val h = HomeworkJson.decode(legacy())
        assertEquals("old", h.id); assertEquals("old-lesson", h.lessonId)
        assertEquals("Химия", h.subject); assertEquals("Старое ДЗ", h.text)
        assertEquals(date, h.assignedDate); assertEquals(date.plusDays(7), h.dueDate)
        assertEquals(LocalDateTime.of(2026,12,15,10,0), h.createdAt)
        assertTrue(h.completed); assertTrue(h.important); assertEquals(HomeworkBindingMode.MANUAL, h.bindingMode)
    }
    @Test fun pendingLegacyPlaceholderIgnored() {
        assertNull(HomeworkJson.decode(legacy().put("bindingMode", "NEXT_LESSON").put("targetLessonId", JSONObject.NULL)).dueDate)
    }
    @Test fun noDeadlinePlaceholderIgnored() {
        assertNull(HomeworkJson.decode(legacy().put("bindingMode", "NO_DEADLINE")).dueDate)
    }
    @Test fun confirmedTargetPreserved() {
        val h = HomeworkJson.decode(legacy().put("bindingMode", "NEXT_LESSON").put("targetLessonId", "next").put("sourceSubgroup", 2))
        assertEquals("next", h.targetLessonId); assertEquals(2, h.sourceSubgroup); assertEquals(date.plusDays(7), h.dueDate)
    }
}
