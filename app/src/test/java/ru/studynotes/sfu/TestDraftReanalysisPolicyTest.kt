package ru.studynotes.sfu

import org.junit.Assert.*
import org.junit.Test
import ru.studynotes.sfu.model.*
import java.time.LocalDate

class TestDraftReanalysisPolicyTest {
    private val draft = Note(lessonId = null, subject = "Test", date = LocalDate.of(2026, 12, 24),
        imagePaths = listOf("page.jpg"), draftText = "draft", status = NoteStatus.DRAFT_READY)

    @Test fun onlyTestDraftsWithOriginalsAreEligible() {
        assertTrue(canReanalyzeTestDraft("test", draft))
        assertFalse(canReanalyzeTestDraft("stable", draft))
        assertFalse(canReanalyzeTestDraft("test", draft.copy(imagePaths = emptyList())))
        assertFalse(canReanalyzeTestDraft("test", draft.copy(draftText = "")))
        assertFalse(canReanalyzeTestDraft("test", draft.copy(finalText = "final")))
        assertFalse(canReanalyzeTestDraft("test", draft.copy(status = NoteStatus.FINAL)))
        assertFalse(canReanalyzeTestDraft("test", draft.copy(status = NoteStatus.FINAL_SYNCED)))
    }
}
