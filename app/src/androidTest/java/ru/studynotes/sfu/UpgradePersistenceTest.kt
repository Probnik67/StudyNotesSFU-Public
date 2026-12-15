package ru.studynotes.sfu

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import org.junit.Assert.*
import org.junit.runner.RunWith
import ru.studynotes.sfu.data.AppRepository
import ru.studynotes.sfu.model.*
import java.io.File
import java.time.*
import org.json.JSONObject

@RunWith(AndroidJUnit4::class)
class UpgradePersistenceTest {
    @Test fun upgradeAndPersist() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(ctx.filesDir, "state.json")
        assertTrue("Legacy state must exist before upgrade", file.exists())
        val before = JSONObject(file.readText())
        val repo = AppRepository(ctx)
        assertEquals(2, repo.selectedSubgroup)
        assertEquals("legacy homework", repo.homeworks.single().text)
        assertEquals(HomeworkBindingMode.MANUAL, repo.homeworks.single().bindingMode)
        assertTrue(repo.homeworks.single().important)
        assertTrue(repo.homeworks.single().completed)
        assertEquals("legacy final", repo.notes.single().finalText)
        assertEquals("legacy draft", repo.notes.single().draftText)
        assertEquals("legacy lesson note", repo.lessonNotes["legacy-1"])
        assertEquals(123L, repo.localOpenAiInputTokens)
        assertEquals(0.125, repo.localOpenAiCostUsd, 0.000001)
        assertEquals(1L, repo.hobbyEstimatedInvocations)
        assertEquals(1, repo.scheduleForSubgroup(1).size)
        assertEquals(1, repo.scheduleForSubgroup(2).size)
        val photo = File(repo.notes.single().imagePaths.single())
        assertTrue(photo.exists())
        val photoBytes = photo.readBytes()
        repo.setUpdateChannel("test")
        val after = JSONObject(file.readText())
        for (key in listOf("notes", "lessonNotes", "lessonNoteDrafts", "homeworkDraftTexts", "homeworkDraftDueDates",
            "schedulesBySubgroup", "originalSchedulesBySubgroup", "openAiOperationUsage", "openAiTopUps",
            "localOpenAiInputTokens", "localOpenAiOutputTokens", "localOpenAiCachedInputTokens", "localOpenAiCostUsd",
            "openAiBalanceCorrectionUsd", "hobbyRequestEvents")) {
            assertEquals("Preserve $key", before.get(key).toString(), after.get(key).toString())
        }
        val old = before.getJSONArray("homeworks").getJSONObject(0)
        val migrated = after.getJSONArray("homeworks").getJSONObject(0)
        for (key in old.keys()) assertEquals("Homework $key", old.get(key), migrated.get(key))
        assertArrayEquals(photoBytes, photo.readBytes())
        val reopened = AppRepository(ctx)
        assertEquals(repo.homeworks, reopened.homeworks)
        assertEquals(repo.notes, reopened.notes)
        val today = LocalDate.now()
        val source = Lesson(id="integration-source", date=today, subject="Integration chemistry", kind="Practice",
            start=LocalTime.of(10,0), end=LocalTime.of(11,0))
        reopened.replaceSchedule(listOf(source), WeekKind.UNKNOWN, 2)
        val pending = reopened.addAutomaticHomework(source, "pending integration")
        assertNull(pending.dueDate)
        val next = source.copy(id="integration-next", date=today.plusDays(14))
        reopened.replaceSchedule(listOf(source,next), WeekKind.UNKNOWN, 2)
        val bound = reopened.homeworks.first { it.id == pending.id }
        assertEquals(next.date, bound.dueDate)
        assertEquals(next.id, bound.targetLessonId)
        assertEquals(bound, AppRepository(ctx).homeworks.first { it.id == pending.id })
    }
}
