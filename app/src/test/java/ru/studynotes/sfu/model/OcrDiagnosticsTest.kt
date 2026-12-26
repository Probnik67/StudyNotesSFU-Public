package ru.studynotes.sfu.model

import org.junit.Assert.*
import org.junit.Test

class OcrDiagnosticsTest {
    @Test fun realHealthHasVersionAndMode() {
        val health = BackendHealth.parse("""{"ok":true,"backend_version":"0.8.67-ocr-review-test","ocrModel":"gpt-5.2","ocrMode":"contextual"}""")
        assertEquals("0.8.67-ocr-review-test", health.version)
        assertEquals("gpt-5.2", health.model)
        assertEquals("contextual", health.mode)
    }

    @Test fun bogusHealthIsNeverSuccess() {
        for (body in listOf("", "<html>OK</html>", "{}", """{"ok":false,"backend_version":"1"}""",
                """{"ok":"true","backend_version":"1"}""", """{"ok":true}""", """{"ok":true,"backend_version":123}""")) {
            assertTrue(body, runCatching { BackendHealth.parse(body) }.isFailure)
        }
    }

    @Test fun diagnosticsRoundTripIncludingUnchangedText() {
        val d = OcrDiagnostics("new-operation", "https://example.test", "gpt-5.2", "review_rejected",
            "no_eligible_fragment", true, 37)
        assertEquals(d, OcrDiagnostics.fromJson(d.toJson()))
        assertTrue(d.reviewLabel().contains("отклонён"))
        assertTrue(d.scienceLabel().contains("сомнительных"))
        val firstPass = d.copy(sameAsPrevious = null, visualReview = "")
        assertEquals(firstPass, OcrDiagnostics.fromJson(firstPass.toJson()))
        assertEquals("Сервер не сообщил", firstPass.reviewLabel())
        assertNull(OcrDiagnostics.fromJson(null))
    }

    @Test fun reviewFailureIsDistinguishedFromNotRequestedAndSuccess() {
        for (status in listOf("review_failed", "review_rejected", "review_incomplete", "skipped_after_retry", "not_requested", "not_eligible")) {
            val d = OcrDiagnostics("x", "https://example.test", "", status, "", false, 1)
            assertNotEquals("Выполнена", d.reviewLabel())
        }
    }
}
