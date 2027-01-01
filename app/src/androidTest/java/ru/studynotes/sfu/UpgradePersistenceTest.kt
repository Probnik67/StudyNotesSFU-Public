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
        assertEquals("legacy final\nпрост-\nранства\nx +\n   2 = 5\n2x²+5x-\n-3x+7=0", repo.notes.single().finalText)
        assertEquals(2, repo.notes.single().manualSubgroup)
        assertTrue(repo.notesForSubgroup(2).any { it.id == "legacy-note" })
        assertFalse(repo.notesForSubgroup(1).any { it.id == "legacy-note" })
        assertEquals("legacy draft", repo.notes.single().draftText)
        assertEquals("legacy lesson note", repo.lessonNotes["legacy-1"])
        assertEquals(123L, repo.localOpenAiInputTokens)
        assertEquals(0.125, repo.localOpenAiCostUsd, 0.000001)
        assertEquals(OcrRecordedUsage(123,12,45,0.125), repo.recordedOcrUsage("legacy-op"))
        assertFalse(repo.scienceWebCheckEnabled)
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
        // New field is absent from legacy state; opt-in metadata survives a save/reopen.
        assertEquals("chatgpt_plan", reopened.notes.single().ocrMode)
        assertEquals(OcrDiagnostics("legacy-ocr", "https://example.test", "gpt-5.2", "skipped_after_retry", "no_eligible_fragment", false, 48), reopened.notes.single().ocrDiagnostics)
        assertNull(reopened.notes.single().scientificVerification)
        assertEquals("legacy history", reopened.notes.single().ocrHistory.single().text)
        assertEquals("legacy-history-id", reopened.notes.single().ocrHistory.single().id)
        val oldNote = reopened.notes.single()
        // A real atomic OCR checkpoint is separate from state.json and original photos.
        val checkpointStore = ru.studynotes.sfu.ai.plan.PlanOcrJournalStore(ctx)
        val oldCheckpointFile = File(ctx.filesDir, "notes/legacy-note/.plan-ocr-checkpoint.json")
        val oldCheckpointBytes = oldCheckpointFile.readBytes()
        val stateBeforeLegacyRecovery = file.readBytes()
        val legacyProgress = checkpointStore.read(oldNote.id)!!
        assertEquals(5, legacyProgress.primaryCount())
        assertEquals(2, legacyProgress.auditCount())
        assertEquals(10, legacyProgress.requests)
        assertEquals(3, legacyProgress.failedAuditPage())
        assertEquals(3, legacyProgress.remaining())
        assertEquals("primary:3", legacyProgress.cached("primary:3")!!.text)
        assertArrayEquals(oldCheckpointBytes, oldCheckpointFile.readBytes())
        // Skip exactly the failed audit, then finish the other two; keep the cached first reading.
        legacyProgress.skipFailedAudit(3)
        checkpointStore.write(oldNote.id, legacyProgress)
        val resumed = checkpointStore.read(oldNote.id)!!
        assertEquals(listOf(3), resumed.skippedAuditPages())
        assertEquals(2, resumed.remaining())
        for (page in 4..5) {
            resumed.runStage("audit:$page", { checkpointStore.write(oldNote.id, resumed) },
                { ru.studynotes.sfu.ai.plan.PlanProtocol.Response("audit:$page", 10, 5) }, { true })
        }
        assertEquals(4, resumed.auditCount())
        assertEquals(0, resumed.remaining())
        assertEquals(12, resumed.requests)
        assertEquals("primary:3", resumed.cached("primary:3")!!.text)
        checkpointStore.delete(oldNote.id, resumed.id)
        assertNull(checkpointStore.read(oldNote.id))

        // Actual JPEG encoder check, without modifying original bitmap or archived photos.
        val synthetic = android.graphics.Bitmap.createBitmap(1200, 1600, android.graphics.Bitmap.Config.ARGB_8888)
        try {
            val random = java.util.Random(81)
            val row = IntArray(synthetic.width)
            for (y in 0 until synthetic.height) {
                for (x in row.indices) row[x] = random.nextInt() or 0xff000000.toInt()
                synthetic.setPixels(row, 0, synthetic.width, 0, y, synthetic.width, 1)
            }
            val pixel = synthetic.getPixel(7, 9)
            val ordinary = ru.studynotes.sfu.ai.plan.PlanPhotoEncoder.prepare(synthetic, false)
            val compact = ru.studynotes.sfu.ai.plan.PlanPhotoEncoder.prepare(synthetic, true)
            assertEquals(94, ordinary.quality)
            assertTrue(compact.compact)
            assertTrue(compact.jpeg.size < ordinary.jpeg.size)
            assertEquals(ordinary.width, compact.width)
            assertEquals(ordinary.height, compact.height)
            assertEquals(pixel, synthetic.getPixel(7, 9))
        } finally { synthetic.recycle() }

        assertArrayEquals(stateBeforeLegacyRecovery, file.readBytes())
        assertArrayEquals(photoBytes, photo.readBytes())
        val checkpoint = ru.studynotes.sfu.ai.plan.PlanOcrJournal("a".repeat(64), true, true, 5)
        val stateBeforeCheckpoint = file.readBytes()
        checkpoint.runStage("primary:1", { checkpointStore.write(oldNote.id, checkpoint) },
            { ru.studynotes.sfu.ai.plan.PlanProtocol.Response("test page", 10, 5) }, { true })
        val restoredCheckpoint = checkpointStore.read(oldNote.id)!!
        assertEquals(1, restoredCheckpoint.primaryCount())
        assertEquals(1, restoredCheckpoint.requests)
        assertEquals("test page", restoredCheckpoint.cached("primary:1")!!.text)
        checkpointStore.delete(oldNote.id, checkpoint.id)
        assertNull(checkpointStore.read(oldNote.id))
        assertArrayEquals(stateBeforeCheckpoint, file.readBytes())
        assertArrayEquals(photoBytes, photo.readBytes())
        assertEquals(oldNote, AppRepository(ctx).noteById(oldNote.id))
        // A newly formatted OCR result must never replace a previously saved final.
        assertEquals(OcrReplacementOutcome.REJECTED, reopened.acceptPlanDraftIfUnchanged(oldNote,
            "legacy final пространства x + 2 = 5", emptyList(), emptyList(), "test", 1))
        assertEquals(oldNote, AppRepository(ctx).noteById(oldNote.id))
        assertArrayEquals(photoBytes, photo.readBytes())
        val draft = "A Fe B"
        val proof = ScientificVerification("applied", oldNote.imagePaths.single(), 2, 4,
            "Fe", listOf(ScientificSource("Reference", "https://openstax.org/books/chemistry-2e")))
        reopened.updateDraft(oldNote.id, draft, listOf(UncertainRange(2, 4)),
            listOf(PageLink(oldNote.imagePaths.single(), 0, draft.length)), emptyList(), "contextual", proof)
        val afterOcr = AppRepository(ctx)
        assertEquals("contextual", afterOcr.notes.single().ocrMode)
        assertEquals(proof, afterOcr.notes.single().scientificVerification)
        afterOcr.saveEditedDraft(oldNote.id, "A Mn B", emptyList(), emptyList())
        val afterEdit = AppRepository(ctx).notes.single().scientificVerification
        assertNotNull(afterEdit)
        assertFalse(afterEdit!!.active)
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
        val saved = AppRepository(ctx)
        val tokens = saved.localOpenAiInputTokens
        val cost = saved.localOpenAiCostUsd
        val notes = saved.notes.toList()
        val homeworks = saved.homeworks.toList()
        val directUrl = "https://study-notes-sfu-backend-testbuild-study-notes-sfu.vercel.app"
        saved.setDirectBackendUrl(directUrl)
        saved.setBackendUrl(directUrl)
        saved.setScienceWebCheck(true)
        val direct = AppRepository(ctx)
        assertEquals(directUrl, direct.backendUrl)
        assertEquals(directUrl, direct.directBackendUrl)
        assertTrue(direct.scienceWebCheckEnabled)
        direct.setScienceWebCheck(false)
        assertEquals(tokens, direct.localOpenAiInputTokens)
        assertEquals(cost, direct.localOpenAiCostUsd, 0.000001)
        assertEquals(notes, direct.notes)
        assertEquals(homeworks, direct.homeworks)
        direct.setBackendUrl(BackendRoute.PRIMARY.url)
        val primary = AppRepository(ctx)
        assertEquals(BackendRoute.PRIMARY.url, primary.backendUrl)
        assertEquals(notes, primary.notes)
        assertEquals(cost, primary.localOpenAiCostUsd, 0.000001)

        // A lower financial checkpoint must not allow charging the same usage again.
        primary.recordOpenAiOperationUsage("legacy-op", 100,10,40,0.1)
        primary.recordOpenAiOperationUsage("legacy-op", 123,12,45,0.125)
        assertEquals(cost, primary.localOpenAiCostUsd, 0.000001)
        assertEquals(tokens, primary.localOpenAiInputTokens)

        // Test a manual archived draft with its original photo, without network.
        val sample = primary.createManualNote("Test draft", today)
        val samplePhoto = File(ctx.filesDir, "notes/${sample.id}/test-photo.png")
        photo.copyTo(samplePhoto, overwrite = true)
        primary.addImage(sample.id, samplePhoto.absolutePath)
        primary.updateDraft(sample.id, "old draft", emptyList(), emptyList(), emptyList(), "contextual")
        val initialDraft = primary.noteById(sample.id)!!
        assertFalse(canReanalyzeTestDraft("stable", initialDraft))
        primary.setUpdateChannel("test")
        assertTrue(canReanalyzeTestDraft(primary.updateChannel, initialDraft))
        assertFalse(primary.replaceTestDraftIfUnchanged(initialDraft, "", emptyList(), emptyList(), emptyList(), "contextual", null))
        assertEquals("old draft", primary.noteById(sample.id)!!.draftText)
        primary.saveEditedDraft(sample.id, "edited draft", emptyList(), emptyList())
        assertFalse(primary.replaceTestDraftIfUnchanged(initialDraft, "stale result", emptyList(), emptyList(), emptyList(), "contextual", null))
        assertEquals("edited draft", primary.noteById(sample.id)!!.draftText)
        val edited = primary.noteById(sample.id)!!
        assertTrue(primary.replaceTestDraftIfUnchanged(edited, "new draft", emptyList(), emptyList(), emptyList(), "contextual", null))
        val checked = AppRepository(ctx)
        assertEquals("new draft", checked.noteById(sample.id)!!.draftText)
        assertEquals(edited.imagePaths, checked.noteById(sample.id)!!.imagePaths)
        assertArrayEquals(photoBytes, samplePhoto.readBytes())
        assertEquals(notes, checked.notes.filter { it.id != sample.id })
        assertEquals(cost, checked.localOpenAiCostUsd, 0.000001)
        val full = "Опыт. Получение комплексных соединений\n2[Co(H2O)6]Cl2 ⇄ Co[CoCl4] + 12H2O"
        checked.saveEditedDraft(sample.id, full, emptyList(), emptyList())
        val expected = checked.noteById(sample.id)!!
        val shorter = "Опыт. Получение комплексных соединений"
        assertEquals(OcrReplacementOutcome.HELD_FOR_REVIEW,
            checked.acceptOcrResultIfUnchanged(expected, shorter, emptyList(), emptyList(), emptyList(), "contextual", null))
        val historyReloaded = AppRepository(ctx)
        val protected = historyReloaded.noteById(sample.id)!!
        assertEquals(full, protected.draftText)
        val candidate = protected.ocrHistory.first()
        assertEquals("candidate", candidate.kind)
        assertEquals(shorter, candidate.text)
        assertTrue(candidate.warnings.any { it.contains("формулы") })
        assertTrue(historyReloaded.useOcrVersion(sample.id, candidate.id))
        val selected = AppRepository(ctx)
        assertEquals(shorter, selected.noteById(sample.id)!!.draftText)
        val previous = selected.noteById(sample.id)!!.ocrHistory.first()
        assertEquals(full, previous.text)
        assertTrue(selected.useOcrVersion(sample.id, previous.id))
        assertEquals(full, selected.noteById(sample.id)!!.draftText)
        assertArrayEquals(photoBytes, samplePhoto.readBytes())
        assertEquals(cost, selected.localOpenAiCostUsd, 0.000001)
        selected.makeFinal(sample.id, "clean copy")
        val finalNote = selected.noteById(sample.id)!!
        assertFalse(canReanalyzeTestDraft("test", finalNote))
        assertFalse(selected.replaceTestDraftIfUnchanged(finalNote, "replacement", emptyList(), emptyList(), emptyList(), "contextual", null))
        assertEquals("clean copy", selected.noteById(sample.id)!!.finalText)

        // Import a past note even when the schedule contains no lessons on that date.
        val past = today.minusMonths(4)
        val beforeSchedules = (1..2).map { selected.scheduleForSubgroup(it) }
        val beforeNotes = selected.notes.toList()
        assertTrue(selected.lessonsForDate(2, past).isEmpty())
        val historic = selected.createManualNote("Historical subject", past, 2)
        assertNull(historic.lessonId)
        val historicPhoto = File(ctx.filesDir, "notes/${historic.id}/historic-photo.png")
        photo.copyTo(historicPhoto)
        selected.addImage(historic.id, historicPhoto.absolutePath)
        selected.updateDraft(historic.id, "Historical draft", emptyList(), emptyList(), emptyList(), "contextual")
        val pastReload = AppRepository(ctx)
        val stored = pastReload.noteById(historic.id)!!
        assertEquals(past, stored.date)
        assertEquals("Historical subject", stored.subject)
        assertEquals(2, stored.manualSubgroup)
        assertEquals("Historical draft", stored.draftText)
        assertArrayEquals(photoBytes, File(stored.imagePaths.single()).readBytes())
        assertTrue(pastReload.notesForSubgroup(2).any { it.id == historic.id })
        assertFalse(pastReload.notesForSubgroup(1).any { it.id == historic.id })
        assertEquals(beforeSchedules, (1..2).map { pastReload.scheduleForSubgroup(it) })
        assertEquals(beforeNotes, pastReload.notes.filter { it.id != historic.id })
        assertEquals(cost, pastReload.localOpenAiCostUsd, 0.000001)
        // Old manual records keep their original, shared archive visibility.
        assertTrue(pastReload.notesForSubgroup(1).any { it.id == sample.id })
        assertTrue(pastReload.notesForSubgroup(2).any { it.id == sample.id })

    }
}
