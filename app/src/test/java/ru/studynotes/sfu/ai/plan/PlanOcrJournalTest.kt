package ru.studynotes.sfu.ai.plan

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import ru.studynotes.sfu.model.Note
import ru.studynotes.sfu.model.PlanSource
import java.io.File
import java.net.SocketTimeoutException
import java.time.LocalDate

class PlanOcrJournalTest {
    private val key = "a".repeat(64)
    private fun response(stage: String) = PlanProtocol.Response(stage, 10, 5)

    @Test fun fivePagesResumeAfterTimeoutWithoutRepeatingCompletedRequests() {
        var journal = PlanOcrJournal(key, true, true, 5)
        var persisted = ""
        val sent = mutableListOf<String>()
        fun run(stage: String, timeout: Boolean = false) =
            journal.runStage(stage, { persisted = journal.toJson().toString() }, {
                sent.add(stage)
                if (timeout) throw SocketTimeoutException("simulated")
                response(stage)
            }, { true })

        (1..3).forEach { run("primary:$it") }
        assertTrue(runCatching { run("primary:4", true) }.exceptionOrNull() is SocketTimeoutException)
        journal = PlanOcrJournal.fromJson(JSONObject(persisted))
        assertEquals(3, journal.primaryCount())
        assertEquals(4, journal.requests)
        assertEquals(8, journal.remaining())
        // Simulate process restart: every earlier successful call is served locally.
        (1..5).forEach { run("primary:$it") }
        run("science")
        (1..2).forEach { run("audit:$it") }
        assertTrue(runCatching { run("audit:3", true) }.isFailure)
        journal = PlanOcrJournal.fromJson(JSONObject(persisted))
        assertEquals(5, journal.primaryCount())
        assertEquals(2, journal.auditCount())
        assertEquals(3, journal.remaining())
        (1..5).forEach { run("primary:$it") }
        run("science")
        (1..5).forEach { run("audit:$it") }
        assertEquals(0, journal.remaining())
        assertEquals(13, journal.requests) // 11 successful + 2 failed
        assertEquals(11, journal.reportedRequests)
        assertEquals(110L, journal.inputTokens)
        assertEquals(55L, journal.outputTokens)
        assertEquals(listOf("primary:1","primary:2","primary:3","primary:4","primary:4","primary:5",
            "science","audit:1","audit:2","audit:3","audit:3","audit:4","audit:5"), sent)
    }

    @Test fun invalidResponseIsNotCachedAndMetadataSurvivesRoundTrip() {
        val journal = PlanOcrJournal(key, true, true, 1)
        var serialized = ""
        journal.runStage("primary:1", { serialized = journal.toJson().toString() },
            { response("invalid") }, { false })
        assertNull(PlanOcrJournal.fromJson(JSONObject(serialized)).cached("primary:1"))
        val source = PlanSource("Reference", "https://example.org")
        val response = PlanProtocol.Response("verified sources", 10, 5, true, listOf(source), 2)
        journal.runStage("science", { serialized = journal.toJson().toString() }, { response }, { true })
        val restored = PlanOcrJournal.fromJson(JSONObject(serialized))
        assertEquals(response, restored.cached("science"))
        assertEquals(2, restored.requests)
        assertEquals(2, restored.reportedRequests)
        assertFalse(serialized.contains("access_token"))
        assertEquals(journal.id, restored.id)
    }

    @Test fun checkpointFingerprintChangesOnPhotoOrderContentModelAccountAndDraft() {
        val a = File.createTempFile("plan-photo-a", ".jpg")
        val b = File.createTempFile("plan-photo-b", ".jpg")
        try {
            a.writeText("a"); b.writeText("b")
            val note = Note(lessonId = null, subject = "Chemistry", date = LocalDate.of(2026, 9, 8),
                imagePaths = listOf(a.absolutePath, b.absolutePath), draftText = "Existing draft")
            fun fp(n: Note = note, account: String = "user-a", model: String = "model-a") =
                PlanOcrJournal.fingerprint(n, account, model)
            val original = fp()
            assertEquals(original, fp())
            assertNotEquals(original, fp(note.copy(draftText = "Edited draft")))
            assertNotEquals(original, fp(note.copy(imagePaths = note.imagePaths.reversed())))
            assertNotEquals(original, fp(account = "user-b"))
            assertNotEquals(original, fp(model = "model-b"))
            a.writeText("z")
            assertNotEquals(original, fp())
        } finally { a.delete(); b.delete() }
    }

    @Test fun streamInterruptionDoesNotBecomeACompletedResponse() {
        val journal = PlanOcrJournal(key, false, false, 1)
        val unfinished = """data: {"type":"response.output_text.delta","delta":"text"}""" + "\n\n"
        val error = runCatching {
            journal.runStage("primary:1", {}, {
                PlanProtocol.readDetailedResponse(unfinished.reader().buffered())
            }, { true })
        }.exceptionOrNull() as PlanException
        assertEquals("stream_interrupted", error.code)
        assertEquals(0, journal.primaryCount())
        assertEquals(1, journal.requests)
    }
}
