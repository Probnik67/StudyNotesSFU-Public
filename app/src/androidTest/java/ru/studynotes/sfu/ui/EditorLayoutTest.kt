package ru.studynotes.sfu.ui

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import ru.studynotes.sfu.data.AppRepository
import ru.studynotes.sfu.model.OcrDiagnostics
import ru.studynotes.sfu.model.OcrReplacementOutcome
import java.io.File

@RunWith(AndroidJUnit4::class)
class EditorLayoutTest {
    @get:Rule val compose = createComposeRule()

    @Test fun diagnosticsDoNotHideDraftOnShortScreen() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = AppRepository(ctx)
        repository.setUpdateChannel("test")
        val note = repository.createManualNote("Layout test")
        val photo = File(ctx.filesDir, "notes/${note.id}/page.png")
        val bitmap = Bitmap.createBitmap(200, 300, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.WHITE)
        photo.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        repository.addImage(note.id, photo.absolutePath)
        val text = "Сохранённый новый черновик.\n" + (1..15).joinToString("\n") { "Строка $it" }
        repository.updateDraft(note.id, text, emptyList(), emptyList(), emptyList(), "contextual", null,
            OcrDiagnostics("test-operation", "https://example.test", "gpt-5.2", "reviewed", "no_eligible_fragment", false, 48, "second_pass", listOf("reviewed")))
        repository.recordOpenAiOperationUsage("test-operation",100,20,30,0.012)
        val previous = repository.noteById(note.id)!!
        assertTrue(repository.acceptOcrResultIfUnchanged(previous, "Другой текст", emptyList(), emptyList(),
            emptyList(), "contextual", null) == OcrReplacementOutcome.HELD_FOR_REVIEW)
        compose.setContent {
            MaterialTheme {
                Box(Modifier.width(330.dp).height(480.dp)) {
                    EditorScreen(repository, note.id) {}
                }
            }
        }
        compose.onNodeWithTag("draft-editor").assertIsDisplayed()
        assertTrue("Editor must have room to show text", compose.onNodeWithTag("draft-editor").fetchSemanticsNode().boundsInRoot.height > 64f)
        compose.onNodeWithText("Сохранить").assertIsDisplayed()
        compose.onNodeWithTag("copy-current-note").assertIsDisplayed()
        compose.onNodeWithText("Модель:", substring = true).assertDoesNotExist()
        compose.onNodeWithContentDescription("Копировать текущий черновик").assertIsDisplayed()
        compose.onNodeWithText("Диагностика", substring = false).performClick()
        compose.onNodeWithText("Стоимость распознавания:", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Модель: gpt-5.2", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Визуальная перепроверка:", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Стр. 1: перепроверена").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Просмотр формул").performScrollTo().performClick()
        compose.onNodeWithTag("formula-preview").assertIsDisplayed()
        compose.onNodeWithText("Закрыть").performClick()
        compose.onNodeWithText("Версии черновика (1)").performClick()
        compose.onNodeWithText("Версии черновика", substring = false).assertIsDisplayed()
        compose.onNodeWithText("Новый результат — требуется сверка", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Использовать версию").assertIsDisplayed()
        compose.onNodeWithText("Копировать конспект").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Закрыть").performClick()
        compose.onNodeWithTag("draft-editor").assertIsDisplayed()
        compose.onNodeWithText("Сохранить").assertIsDisplayed()
        assertTrue(repository.noteById(note.id)?.draftText == text)
    }
}
