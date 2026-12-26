package ru.studynotes.sfu.model

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ScientificVerificationTest {
    private val source = ScientificSource("Reference", "https://openstax.org/books/chemistry-2e")
    private val entry = ScientificVerification("applied", "page.jpg", 2, 4, "Fe", listOf(source))

    @Test fun editShiftsButDoesNotReattribute() {
        assertTrue(entry.matches("A Fe B"))
        val moved = entry.afterEdit("A Fe B", "ABC Fe B")
        assertEquals(4, moved.textStart)
        assertTrue(moved.matches("ABC Fe B"))
        assertTrue(entry.afterEdit("A Fe B", "A Fe BC").matches("A Fe BC"))
        assertFalse(entry.afterEdit("A Fe B", "A Mn B").active)
        assertFalse(entry.afterEdit("A Fe B", "A Fxe B").active)
    }

    @Test fun oldAndMalformedMetadataIsOptional() {
        assertNull(ScientificVerificationCodec.fromStorage(null, "A Fe B", listOf("page.jpg")))
        assertNull(ScientificVerificationCodec.fromStorage(JSONObject(), "A Fe B", listOf("page.jpg")))
        assertNull(ScientificVerificationCodec.fromStorage(ScientificVerificationCodec.toJson(entry), "A Fe B", emptyList()))
        assertEquals(entry, ScientificVerificationCodec.fromStorage(ScientificVerificationCodec.toJson(entry), "A Fe B", listOf("page.jpg")))
        assertFalse(ScientificVerificationCodec.fromStorage(ScientificVerificationCodec.toJson(entry), "A Mn B", listOf("page.jpg"))!!.active)
    }

    @Test fun unsafeSourceLinksRejected() {
        listOf("javascript:alert(1)", "http://example.org", "https://user@example.org", "https://example.org:8080", "file:///etc/passwd")
            .forEach { assertFalse(it, ScientificVerificationCodec.isSafeHttps(it)) }
        assertTrue(ScientificVerificationCodec.isSafeHttps(source.url))
    }

    @Test fun pythonCodePointOffsetIsNotUtf16Offset() {
        val raw = "🧪 A Fe"
        val meta = JSONObject().put("status", "applied").put("pageIndex", 0)
            .put("pageTextStart", 4).put("pageTextEnd", 6)
            .put("sources", JSONArray().put(JSONObject().put("url", source.url).put("title", source.title)))
        val root = JSONObject().put("scientificVerification", meta)
            .put("pageLinks", JSONArray().put(JSONObject().put("pageIndex", 0).put("textStart", 0).put("textEnd", 5)))
        val decoded = ScientificVerificationCodec.fromBackend(root, listOf("page.jpg"), raw, raw) { it }!!
        assertEquals("Fe", decoded.excerpt)
        assertEquals(5, decoded.textStart)
        assertEquals(7, decoded.textEnd)
        assertNull(pythonOffsetToUtf16(raw, 7))
        meta.put("pageTextEnd", 7)
        assertNull(ScientificVerificationCodec.fromBackend(root, listOf("page.jpg"), raw, raw) { it })
    }
}
