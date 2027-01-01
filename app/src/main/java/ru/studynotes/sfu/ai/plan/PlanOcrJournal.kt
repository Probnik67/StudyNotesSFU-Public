package ru.studynotes.sfu.ai.plan

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import ru.studynotes.sfu.model.Note
import ru.studynotes.sfu.model.PlanSource
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/** Private checkpoint for one OCR operation, never part of a saved draft or clean copy.
 * A completed provider response is replayed locally, not requested again. */
internal class PlanOcrJournal(
    val fingerprint: String, val review: Boolean, val science: Boolean, val totalPages: Int,
    val id: String = UUID.randomUUID().toString(),
    var requests: Int = 0, var reportedRequests: Int = 0,
    var inputTokens: Long = 0, var outputTokens: Long = 0,
    var lastError: String = "",
    private val completed: MutableMap<String, PlanProtocol.Response> = linkedMapOf()
) {
    fun cached(stage: String): PlanProtocol.Response? = completed[stage]
    fun primaryCount(): Int = (1..totalPages).count { cached("primary:$it") != null }
    fun auditCount(): Int = (1..totalPages).count { cached("audit:$it") != null }
    fun remaining(): Int = totalPages - primaryCount() +
        (if (review) totalPages - auditCount() else 0) +
        (if (science && cached("science") == null) 1 else 0)

    /** Count a deliberate attempt before sending. Never automatically replay failures.
     * Only complete, validated replies are reusable, including their original usage. */
    fun runStage(stage: String, save: () -> Unit, request: () -> PlanProtocol.Response,
                 valid: (PlanProtocol.Response) -> Boolean): PlanProtocol.Response {
        cached(stage)?.let { return it }
        requests++
        lastError = ""
        save()
        val reply = request()
        val input = reply.inputTokens
        val output = reply.outputTokens
        if (input != null && output != null) {
            reportedRequests++
            inputTokens += input
            outputTokens += output
        }
        if (valid(reply)) completed[stage] = reply
        save()
        return reply
    }

    fun toJson(): JSONObject = JSONObject()
        .put("schema", 1).put("fingerprint", fingerprint).put("review", review).put("science", science)
        .put("totalPages", totalPages).put("id", id).put("requests", requests)
        .put("reportedRequests", reportedRequests).put("inputTokens", inputTokens).put("outputTokens", outputTokens)
        .put("lastError", lastError.take(2000))
        .put("completed", JSONObject().apply {
            completed.forEach { (key, response) ->
                put(key, JSONObject().put("text", response.text)
                    .put("input", response.inputTokens ?: JSONObject.NULL)
                    .put("output", response.outputTokens ?: JSONObject.NULL)
                    .put("searched", response.searched).put("searchCalls", response.searchCalls)
                    .put("sources", JSONArray().apply {
                        response.sources.forEach { put(JSONObject().put("title", it.title).put("url", it.url)) }
                    }))
            }
        })

    companion object {
        fun fromJson(root: JSONObject): PlanOcrJournal {
            require(root.getInt("schema") == 1)
            val pages = root.getInt("totalPages")
            require(pages > 0)
            val fingerprint = root.getString("fingerprint")
            require(fingerprint.matches(Regex("[a-f0-9]{64}")))
            val id = root.getString("id")
            require(runCatching { UUID.fromString(id) }.isSuccess)
            val review = root.getBoolean("review")
            val science = root.getBoolean("science")
            val requests = root.getInt("requests")
            val reported = root.getInt("reportedRequests")
            val input = root.getLong("inputTokens")
            val output = root.getLong("outputTokens")
            require(requests >= 0 && reported in 0..requests && input >= 0 && output >= 0)
            val records = root.getJSONObject("completed")
            val completed = linkedMapOf<String, PlanProtocol.Response>()
            require(records.length() <= requests)
            for (key in records.keys()) {
                val page = key.substringAfter(':', "").toIntOrNull()
                require(key == "science" && science ||
                    page != null && page in 1..pages && (key == "primary:$page" || review && key == "audit:$page"))
                val entry = records.getJSONObject(key)
                val text = entry.getString("text")
                require(text.isNotBlank() && text.length <= 300_000)
                val a = entry.getJSONArray("sources")
                require(a.length() <= 30)
                val sources = (0 until a.length()).mapNotNull { i ->
                    a.getJSONObject(i).let { PlanSource.parse(it.getString("title"), it.getString("url")) }
                }
                completed[key] = PlanProtocol.Response(text,
                    entry.optLong("input", -1).takeIf { it >= 0 }, entry.optLong("output", -1).takeIf { it >= 0 },
                    entry.getBoolean("searched"), sources, entry.getInt("searchCalls"))
            }
            return PlanOcrJournal(fingerprint, review, science, pages, id, requests, reported, input, output, root.optString("lastError").take(2000), completed)
        }

        /** Bind to the exact note, ordered photo bytes and account/model. No credentials in checkpoints. */
        fun fingerprint(note: Note, account: String, model: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
            fun field(value: String) {
                val bytes = value.toByteArray(Charsets.UTF_8)
                digest.update(bytes.size.toString().toByteArray(Charsets.US_ASCII))
                digest.update(0.toByte())
                digest.update(bytes)
            }
            field("plan-ocr-journal-v1")
            field(account); field(model); field(note.toString())
            note.imagePaths.forEach { path ->
                val hash = MessageDigest.getInstance("SHA-256")
                File(path).inputStream().use { stream ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val n = stream.read(buffer)
                        if (n < 0) break
                        hash.update(buffer, 0, n)
                    }
                }
                digest.update(hash.digest())
            }
            return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
        }
    }
}

internal data class PlanResumeInfo(val review: Boolean, val science: Boolean, val primary: Int,
                                   val total: Int, val audited: Int, val remaining: Int, val requests: Int, val lastError: String)

internal class PlanOcrJournalStore(private val context: Context) {
    private fun file(noteId: String): AtomicFile {
        require(noteId.matches(Regex("[A-Za-z0-9_-]{1,128}")))
        return AtomicFile(File(context.filesDir, "notes/$noteId/.plan-ocr-checkpoint.json"))
    }
    fun read(noteId: String): PlanOcrJournal? {
        val atomic = file(noteId)
        if (!atomic.baseFile.exists() && !File(atomic.baseFile.path + ".bak").exists()) return null
        return try {
            val bytes = atomic.readFully()
            require(bytes.size <= 32 * 1024 * 1024)
            PlanOcrJournal.fromJson(JSONObject(String(bytes, Charsets.UTF_8)))
        } catch (_: Exception) {
            throw PlanException("Не удалось прочитать сохранённый прогресс. Для новой попытки выбери «Начать заново».", "checkpoint_read")
        }
    }
    fun write(noteId: String, journal: PlanOcrJournal) {
        val atomic = file(noteId)
        try {
            val bytes = journal.toJson().toString().toByteArray(Charsets.UTF_8)
            require(bytes.size <= 32 * 1024 * 1024)
            val output = atomic.startWrite()
            try { output.write(bytes); atomic.finishWrite(output) }
            catch (e: Exception) { atomic.failWrite(output); throw e }
        } catch (_: Exception) {
            throw PlanException("Не удалось сохранить промежуточный результат. Проверь свободное место. Конспект не изменён.", "checkpoint_write")
        }
    }
    fun delete(noteId: String, expectedId: String? = null) {
        if (expectedId == null || read(noteId)?.id == expectedId) file(noteId).delete()
    }
}
