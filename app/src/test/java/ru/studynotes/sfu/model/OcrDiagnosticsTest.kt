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

    @Test fun paidOcrRequiresNewProtocolAndVersion() {
        assertFalse(BackendHealth("0.8.65-ocr-test","gpt-5.2","contextual",2).supportsPaidOcr())
        assertFalse(BackendHealth("0.8.72","gpt-5.2","contextual").supportsPaidOcr())
        assertTrue(BackendHealth("0.8.72-ocr-budget-test","gpt-5.2","contextual",2).supportsPaidOcr())
        assertFalse(isProjectDeploymentUrl("https://example.test"))
        assertTrue(isProjectDeploymentUrl("https://study-notes-sfu-backend-abc-study-notes-sfu.vercel.app"))
    }

    @Test fun costsAndActualVersionArePersisted() {
        val usage = OcrRecordedUsage(100,20,30,0.012,0)
        val d = OcrDiagnostics("op","https://example.test","gpt-5.2","review_partial","",false,32,
            "fragment_review",listOf("review_partial"),"0.8.72-ocr-budget-test",usage,
            listOf(OcrUsageStage("first_read",usage)),1,2)
        assertEquals(d,OcrDiagnostics.fromJson(d.toJson()))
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

    @Test fun partialReviewIsReportedPageByPageAndPersisted() {
        val d = OcrDiagnostics("op","https://example.test","gpt-5.2","review_partial","",false,32,
            "second_pass",listOf("reviewed","review_loss"))
        assertEquals(d,OcrDiagnostics.fromJson(d.toJson()))
        assertTrue(d.reviewLabel().contains("Частично"))
        assertEquals(listOf("Стр. 1: перепроверена","Стр. 2: первое чтение: возможная потеря текста"),d.pageReviewLabels())
        assertEquals(emptyList<String>(), OcrDiagnostics.readPageStatuses(null))
        assertEquals(listOf("unknown"),OcrDiagnostics.readPageStatuses(org.json.JSONArray().put("invalid")))
    }

    @Test fun reviewFailureIsDistinguishedFromNotRequestedAndSuccess() {
        for (status in listOf("review_failed", "review_rejected", "review_incomplete", "skipped_after_retry", "not_requested", "not_eligible")) {
            val d = OcrDiagnostics("x", "https://example.test", "", status, "", false, 1)
            assertNotEquals("Выполнена", d.reviewLabel())
        }
    }

    @Test fun planDetailsRoundTripDoesNotCreatePaidApiUsage() {
        val details = PlanOcrDetails(requests=3, reportedRequests=2, inputTokens=100, outputTokens=50,
            recheckedPages=1, resolvedMarkers=2, remainingMarkers=1, scienceStatus="sources",
            scienceText="Report", sources=listOf(PlanSource("Source", "https://example.org")),
            fullReview=true, textEdits=1, unresolved=1, searchCalls=1, citationCount=1, scienceUsedPages=1,
            layoutJoins=5, wordJoins=2, formulaJoins=1, repeatedOperatorJoins=1,
            changes=listOf(PlanReviewChange(1,2,"old","new")))
        val diagnostics = OcrDiagnostics("op", "https://api.openai.com/v1", "m", "", "", null, 2, planDetails=details)
        val restored = OcrDiagnostics.fromJson(diagnostics.toJson())!!
        assertEquals(details, restored.planDetails)
        val legacyDetails = details.toJson().apply { remove("layoutJoins"); remove("wordJoins"); remove("formulaJoins"); remove("repeatedOperatorJoins") }
        val legacy = PlanOcrDetails.fromJson(legacyDetails)!!
        assertNull(legacy.layoutJoins)
        assertNull(legacy.repeatedOperatorJoins)
        assertFalse(legacy.toJson().has("repeatedOperatorJoins"))
        assertFalse(legacy.toJson().has("layoutJoins"))
        assertTrue(diagnostics.copySummary("0.8.80", "chatgpt_plan").contains("Объединено переносов строк: 5"))
        assertTrue(diagnostics.copySummary("0.8.80", "chatgpt_plan").contains("Подтверждённых повторов математического знака при переносе: 1"))
        assertNull(restored.usage)
        assertNull(OcrDiagnostics.fromJson(diagnostics.toJson().apply { remove("planDetails") })!!.planDetails)
    }
    @Test fun diagnosticExportSeparatesScienceReportAndOmitsIdentifiers() {
        val plan = PlanOcrDetails(requests=5, reportedRequests=5, inputTokens=47876, outputTokens=5583,
            recheckedPages=2, fullReview=true, textEdits=3, unresolved=5, scienceStatus="sources",
            searchCalls=4, citationCount=9, scienceText="Full report",
            sources=listOf(PlanSource("Reference", "https://example.org")),
            changes=listOf(PlanReviewChange(1,2,"old","new")), reviewWarnings=listOf("Check formula"))
        val diagnostics = OcrDiagnostics("private-request", "https://private.example", "gpt-6.3-astra",
            "", "", null, 197, planDetails=plan)
        val export = diagnostics.copySummary("0.8.78", "chatgpt_plan", listOf("Draft warning"))
        for (part in listOf("0.8.78", "197", "47876", "5583", "5", "Check formula", "Draft warning", "«old» → «new»"))
            assertTrue(export.contains(part))
        assertFalse(export.contains("private-request"))
        assertFalse(export.contains("private.example"))
        assertFalse(export.contains("Full report"))
        assertTrue(plan.copyScienceReport().contains("Full report"))
        assertTrue(plan.copyScienceReport().contains("https://example.org"))
    }

}

