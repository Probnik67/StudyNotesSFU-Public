package ru.studynotes.sfu.model

import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class OcrDraftHistoryTest {
    @Test fun wrappedWordDoesNotCauseFalseOmission() {
        val old = "Рассмотрение свойств химических со-\nединений в водной среде.\nNaCl → Na+ + Cl-"
        val updated = "Рассмотрение свойств химических соединений в водной среде.\nNaCl → Na+ + Cl-"
        assertTrue(OcrCoverageComparison.warnings(old,updated).isEmpty())
        assertTrue(OcrCoverageComparison.warnings(old,updated.substringBeforeLast("\n")).any { it.contains("формулы") })
    }

    @Test fun missingEquationIsNotMaskedByHeading() {
        val old = "Опыт 2. Свойства комплексов\n2[Co(H2O)6]Cl2 ⇄ Co[CoCl4] + 12H2O"
        val warnings = OcrCoverageComparison.warnings(old, "Опыт 2. Свойства комплексов")
        assertTrue(warnings.any { it.contains("формулы") && it.contains("CoCl4") })
    }

    @Test fun wrappingAndFormattingAreNotLosses() {
        val previous = "Получение комплексных соединений\n2[Co(H2O)6]Cl2 ⇄ Co[CoCl4] + 12H2O"
        val new = "Получение комплексных\nсоединений\n2[Co(H₂O)₆]Cl₂ ↔ Co[CoCl₄] + 12H₂O"
        assertTrue(OcrCoverageComparison.warnings(previous, new).isEmpty())
    }

    @Test fun changedWordInOtherwiseIntactProseIsNotAnOmission() {
        val old = "При обработке используют избыток соли"
        val candidate = "При обработке используют избыток комплексообразователя"
        assertTrue(OcrCoverageComparison.warnings(old, candidate).isEmpty())
    }

    @Test fun removedProseLineWithDifferentNeighborStillWarns() {
        val old = "При обработке используют избыток соли\nДлинное описание наблюдения реакции"
        val candidate = "При обработке используют избыток комплексообразователя"
        assertTrue(OcrCoverageComparison.warnings(old, candidate).any { it.contains("наблюдения") })
    }

    @Test fun historyKeepsMetadataAndLimitsEntries() {
        val v = OcrDraftVersion(text = "Fe", imagePaths = listOf("photo"),
            uncertainRanges = listOf(UncertainRange(0,2)),
            pageLinks = listOf(PageLink("photo",0,2)),
            sourceAnchors = listOf(SourceAnchor("photo",0,2,0,1000)),
            ocrMode = "contextual", scientificVerification = null,
            diagnostics = OcrDiagnostics("op","https://example.test","gpt-5.2","review_partial","",false,32,"second_pass",listOf("reviewed","review_loss")),
            kind = "candidate", warnings = listOf("Возможная потеря формулы"))
        assertEquals(listOf(v), OcrDraftHistoryCodec.decode(OcrDraftHistoryCodec.encode(listOf(v))))
        val entries = (1..10).fold(emptyList<OcrDraftVersion>()) { acc, i ->
            OcrDraftVersion.prepend(acc, v.copy(id = "$i", text = "Text $i")) }
        assertEquals(6, entries.size)
        assertEquals("10", entries.first().id)
        assertEquals(6, OcrDraftVersion.prepend(entries, entries.first()).size)
        assertEquals(emptyList<OcrDraftVersion>(), OcrDraftHistoryCodec.decode(JSONArray().put("invalid")))
    }
}
