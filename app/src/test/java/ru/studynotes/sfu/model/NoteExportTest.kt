package ru.studynotes.sfu.model

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class NoteExportTest {
    @Test fun copyExactlyOneNoteWithoutReformatting() {
        val text = "прост-\nранства\n\n   x +\n2 = 3"
        assertEquals("Дисциплина: Математика\nДата: 2026-09-08\n\n$text",
            singleNoteExport("Математика", LocalDate.of(2026,9,8), text))
    }
}
