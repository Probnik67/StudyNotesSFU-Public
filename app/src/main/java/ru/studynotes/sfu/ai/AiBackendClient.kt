package ru.studynotes.sfu.ai

import ru.studynotes.sfu.security.BackendRequestSigner

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import org.json.JSONArray
import org.json.JSONObject
import ru.studynotes.sfu.model.*
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import kotlin.math.max
import kotlin.math.roundToInt

class AiBackendClient(private val baseUrl: String) {
    data class UsageInfo(
        val inputTokens: Int = 0,
        val cachedInputTokens: Int = 0,
        val outputTokens: Int = 0,
        val costUsd: Double = 0.0
    )

    data class DraftResult(
        val text: String,
        val uncertainRanges: List<UncertainRange>,
        val pageLinks: List<PageLink>,
        val sourceAnchors: List<SourceAnchor>,
        val operationId: String,
        val usage: UsageInfo,
        val ocrMode: String = "",
        val scientificVerification: ScientificVerification? = null,
        val diagnostics: OcrDiagnostics? = null
    )

    class BillableAnalyzeException(
        message: String,
        val operationId: String,
        val usage: UsageInfo
    ) : Exception(message)

    data class FinalizeResult(val status: String, val usage: UsageInfo)

    data class UsageSummary(
        val todayUsd: Double,
        val monthUsd: Double,
        val allTimeUsd: Double,
        val monthRequests: Int,
        val analyzeUsd: Double,
        val finalizeUsd: Double,
        val inputTokens: Int,
        val outputTokens: Int,
        val month: String,
        val estimatedRemainingUsd: Double,
        val remainingInputTokenEquivalent: Long,
        val remainingOutputTokenEquivalent: Long
    )

    private data class PreparedImage(val pageIndex: Int, val bytes: ByteArray)
    private data class NormalizedText(val text: String, val offsetMap: IntArray)

    fun health(): BackendHealth {
        require(baseUrl.isNotBlank()) { "Адрес backend не настроен" }
        // Unique URL + no-cache headers; a redirect or HTML page is not a health response.
        val conn = (URL(baseUrl.trimEnd('/') + "/health?probe=" + UUID.randomUUID()).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 8_000
            readTimeout = 8_000
            useCaches = false
            instanceFollowRedirects = false
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Cache-Control", "no-cache, no-store")
            setRequestProperty("Pragma", "no-cache")
        }
        return try {
            val code = conn.responseCode
            if (code != 200) error("HTTP $code")
            val body = conn.inputStream.reader(Charsets.UTF_8).use { reader ->
                val buffer = CharArray(4096)
                val result = StringBuilder()
                while (true) {
                    val count = reader.read(buffer)
                    if (count < 0) break
                    result.append(buffer, 0, count)
                    require(result.length <= 16_384) { "Слишком большой ответ /health" }
                }
                result.toString()
            }
            BackendHealth.parse(body)
        } finally { conn.disconnect() }
    }

    fun analyze(note: Note, lesson: Lesson?, scienceWebCheck: Boolean = false, onProgress: (String) -> Unit = {}): DraftResult {
        val started = System.nanoTime()
        onProgress("Проверка версии сервера…")
        val health = health()
        require(health.supportsPaidOcr()) {
            "Backend ${health.version} устарел для распознавания. Нужен 0.8.72 или новее. Фото не отправлены."
        }
        val prepared = note.imagePaths.mapIndexed { index, path ->
            onProgress("Подготовка фотографии ${index + 1}/${note.imagePaths.size}…")
            PreparedImage(index, optimizeForUpload(File(path)))
        }

        val operationId = UUID.randomUUID().toString()
        onProgress("Отправка на сервер…")
        val root = try {
            postMultipartAnalyze(note, lesson, prepared, operationId, scienceWebCheck) {
                onProgress("OpenAI анализирует конспект…")
            }
        } catch (e: BillableAnalyzeException) {
            throw e
        } catch (e: Exception) {
            // If the HTTP connection itself broke after OpenAI had already answered, try to
            // recover the server-side financial checkpoint before reporting the error.
            val recovered = runCatching { operationUsage(operationId) }.getOrNull() ?: UsageInfo()
            throw BillableAnalyzeException(e.message ?: "Ошибка соединения", operationId, recovered)
        }
        onProgress("Получение черновика…")

        val rawText = root.getString("draftText")
        val ocrMode = root.optString("ocrMode")
        val contextual = ocrMode == "contextual"
        // New drafts are already normalized by OCR. Never reinterpret formula punctuation on the client.
        val normalized = if (contextual) NormalizedText(rawText, IntArray(rawText.length + 1) { it })
            else normalizeHyphenatedLineBreaks(rawText)
        val text = normalized.text
        fun offset(value: Int): Int? = pythonOffsetToUtf16(rawText, value)?.let {
            remapOffset(normalized.offsetMap, it)
        }
        val uncertainJson = root.optJSONArray("uncertain") ?: JSONArray()
        val pageLinksJson = root.optJSONArray("pageLinks") ?: JSONArray()
        val anchorsJson = root.optJSONArray("sourceAnchors") ?: JSONArray()
        val uncertain = if (contextual) (0 until uncertainJson.length()).mapNotNull { i ->
            val o = uncertainJson.optJSONObject(i) ?: return@mapNotNull null
            val a = offset(o.optInt("start", -1)) ?: return@mapNotNull null
            val b = offset(o.optInt("end", -1)) ?: return@mapNotNull null
            if (a < b) UncertainRange(a, b) else null
        } else emptyList()
        val pageLinks = (0 until pageLinksJson.length()).mapNotNull { i ->
            val o = pageLinksJson.optJSONObject(i) ?: return@mapNotNull null
            val pageIndex = o.optInt("pageIndex", -1)
            val path = note.imagePaths.getOrNull(pageIndex) ?: return@mapNotNull null
            val rawStart = o.optInt("textStart", -1)
            val rawEnd = o.optInt("textEnd", -1)
            val a = offset(rawStart) ?: return@mapNotNull null
            // Backend's pageLinks end is inclusive; new contextual chunks use half-open ranges.
            // Separators between pages are two newlines, including for an empty page.
            val nextStart = pageLinksJson.optJSONObject(i + 1)?.optInt("textStart", -1)
            val count = rawText.codePointCount(0, rawText.length)
            val end = if (contextual && rawEnd >= rawStart && rawEnd <= count) {
                val limit = if (nextStart != null && nextStart.toLong() >= rawStart.toLong() + 2 && nextStart <= count) nextStart - 2 else count
                (rawEnd.toLong() + 1).coerceIn(rawStart.toLong(), minOf(count, limit).toLong()).toInt()
            } else rawEnd
            val b = offset(end) ?: return@mapNotNull null
            if (a <= b) PageLink(path, a, b) else null
        }
        val sourceAnchors = (0 until anchorsJson.length()).mapNotNull { i ->
            val o = anchorsJson.optJSONObject(i) ?: return@mapNotNull null
            val path = note.imagePaths.getOrNull(o.optInt("pageIndex", -1)) ?: return@mapNotNull null
            val a = offset(o.optInt("textStart", -1)) ?: return@mapNotNull null
            val b = offset(o.optInt("textEnd", -1)) ?: return@mapNotNull null
            val top = o.optInt("yTop", 0).coerceIn(0, 1000)
            val bottom = o.optInt("yBottom", 1000).coerceIn(0, 1000)
            if (a < b && top < bottom) SourceAnchor(path, a, b, top, bottom) else null
        }
        val science = ScientificVerificationCodec.fromBackend(root, note.imagePaths, rawText, text) {
            remapOffset(normalized.offsetMap, it)
        }
        return DraftResult(
            text,
            uncertain,
            pageLinks,
            sourceAnchors,
            root.optString("operationId", operationId).ifBlank { operationId },
            parseUsage(root.optJSONObject("usage")),
            ocrMode,
            science,
            OcrDiagnostics(
                operationId = root.optString("operationId", operationId).ifBlank { operationId },
                backendUrl = baseUrl,
                model = root.optString("ocrModel"),
                visualReview = root.optString("ocrReview"),
                scienceReview = root.optJSONObject("scientificVerification")?.optString("status").orEmpty(),
                sameAsPrevious = note.draftText.takeIf { it.isNotBlank() }?.let { it == text },
                seconds = ((System.nanoTime() - started) / 1_000_000_000L).toInt().coerceAtLeast(0),
                strategy = root.optString("ocrReviewStrategy"),
                pageReviewStatuses = OcrDiagnostics.readPageStatuses(root.optJSONArray("ocrReviewPages")),
                backendVersion = root.optString("backendVersion"),
                usage = OcrRecordedUsage.fromJson(root.optJSONObject("usage")),
                usageStages = OcrUsageStage.read(root.optJSONArray("usageBreakdown")),
                editsApplied = root.optInt("ocrReviewEditsApplied",-1).takeIf { it >= 0 },
                editsSkipped = root.optInt("ocrReviewEditsSkipped",-1).takeIf { it >= 0 }
            )
        )
    }

    fun finalize(note: Note, lesson: Lesson?, finalText: String): FinalizeResult {
        val body = JSONObject()
            .put("noteId", note.id)
            .put("subject", note.subject)
            .put("date", note.date.toString())
            .put("lessonType", lesson?.kind ?: "")
            .put("teacher", lesson?.teacher ?: "")
            .put("finalText", finalText)
        val root = postJson("/notes/finalize", body)
        return FinalizeResult(root.optString("status", "ok"), parseUsage(root.optJSONObject("usage")))
    }

    fun usage(): UsageSummary {
        val conn = open("GET", "/usage")
        val text = try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) error("Backend HTTP $code: $body")
            body
        } finally { conn.disconnect() }
        val o = JSONObject(text)
        return UsageSummary(
            todayUsd = o.optDouble("todayUsd", 0.0),
            monthUsd = o.optDouble("monthUsd", 0.0),
            allTimeUsd = o.optDouble("allTimeUsd", 0.0),
            monthRequests = o.optInt("monthRequests", 0),
            analyzeUsd = o.optDouble("analyzeUsd", 0.0),
            finalizeUsd = o.optDouble("finalizeUsd", 0.0),
            inputTokens = o.optInt("inputTokens", 0),
            outputTokens = o.optInt("outputTokens", 0),
            month = o.optString("month", ""),
            estimatedRemainingUsd = o.optDouble("estimatedRemainingUsd", 0.0),
            remainingInputTokenEquivalent = o.optLong("remainingInputTokenEquivalent", 0L),
            remainingOutputTokenEquivalent = o.optLong("remainingOutputTokenEquivalent", 0L)
        )
    }

    private fun postMultipartAnalyze(
        note: Note,
        lesson: Lesson?,
        images: List<PreparedImage>,
        operationId: String,
        scienceWebCheck: Boolean,
        onUploadComplete: () -> Unit
    ): JSONObject {
        val fields = listOf(
            "noteId" to note.id,
            "subject" to note.subject,
            "date" to note.date.toString(),
            "lessonType" to (lesson?.kind ?: ""),
            "teacher" to (lesson?.teacher ?: ""),
            "operationId" to operationId,
            "scienceWebCheck" to scienceWebCheck.toString()
        )

        val contentSha256 = BackendRequestSigner.analyzeContentSha256(
            fields = fields,
            images = images.map { it.pageIndex to it.bytes }
        )

        val boundary = "StudyNotesSFU-${UUID.randomUUID()}"
        val conn = open("POST", "/notes/analyze-v2", contentSha256).apply {
            instanceFollowRedirects = false
            setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            doOutput = true
            setChunkedStreamingMode(64 * 1024)
        }

        try {
            DataOutputStream(conn.outputStream.buffered()).use { out ->
                fun field(name: String, value: String) {
                    out.writeBytes("--$boundary\r\n")
                    out.writeBytes("Content-Disposition: form-data; name=\"$name\"\r\n")
                    out.writeBytes("Content-Type: text/plain; charset=UTF-8\r\n\r\n")
                    out.write(value.toByteArray(Charsets.UTF_8))
                    out.writeBytes("\r\n")
                }
                field("noteId", note.id)
                field("subject", note.subject)
                field("date", note.date.toString())
                field("lessonType", lesson?.kind ?: "")
                field("teacher", lesson?.teacher ?: "")
                field("operationId", operationId)
                field("scienceWebCheck", scienceWebCheck.toString())

                images.sortedBy { it.pageIndex }.forEach { img ->
                    out.writeBytes("--$boundary\r\n")
                    out.writeBytes("Content-Disposition: form-data; name=\"images\"; filename=\"page_${img.pageIndex + 1}.jpg\"\r\n")
                    out.writeBytes("Content-Type: image/jpeg\r\n\r\n")
                    out.write(img.bytes)
                    out.writeBytes("\r\n")
                }
                out.writeBytes("--$boundary--\r\n")
                out.flush()
            }
            onUploadComplete()
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                val root = runCatching { JSONObject(text) }.getOrNull()
                val detail = root?.optJSONObject("detail")
                val message = detail?.optString("message")?.takeIf { it.isNotBlank() }
                    ?: "Backend HTTP $code: $text"
                val billedOperationId = detail?.optString("operationId")?.takeIf { it.isNotBlank() } ?: operationId
                val usage = parseUsage(detail?.optJSONObject("usage"))
                throw BillableAnalyzeException(message, billedOperationId, usage)
            }
            return JSONObject(text)
        } finally {
            conn.disconnect()
        }
    }

    private fun operationUsage(operationId: String): UsageInfo {
        val conn = open(
            "GET",
            "/operations/$operationId",
            BackendRequestSigner.sha256Hex(
                operationId.toByteArray(Charsets.UTF_8)
            )
        )
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) return UsageInfo()
            val root = JSONObject(text)
            parseUsage(root.optJSONObject("usage"))
        } finally {
            conn.disconnect()
        }
    }

    private fun postJson(path: String, body: JSONObject): JSONObject {
        val bodyBytes = body.toString().toByteArray(Charsets.UTF_8)
        val contentSha256 = BackendRequestSigner.sha256Hex(bodyBytes)
        val conn = open("POST", path, contentSha256)
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        conn.doOutput = true
        return try {
            conn.outputStream.use { it.write(bodyBytes) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) error("Backend HTTP $code: $text")
            JSONObject(text)
        } finally { conn.disconnect() }
    }

    private fun open(method: String, path: String, contentSha256: String = BackendRequestSigner.emptyContentSha256()): HttpURLConnection {
        require(baseUrl.isNotBlank()) { "Адрес backend не настроен" }
        return (URL(baseUrl.trimEnd('/') + path).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 30_000
            readTimeout = 240_000
            useCaches = false

            if (path != "/health") {
                val auth = BackendRequestSigner.create(method, path, contentSha256)
                setRequestProperty("X-StudyNotes-Key-Id", auth.keyId)
                setRequestProperty("X-StudyNotes-Timestamp", auth.timestamp)
                setRequestProperty("X-StudyNotes-Nonce", auth.nonce)
                setRequestProperty("X-StudyNotes-Content-SHA256", auth.contentSha256)
                setRequestProperty("X-StudyNotes-Signature", auth.signature)
            }
        }
    }

    private fun parseUsage(o: JSONObject?): UsageInfo = if (o == null) UsageInfo() else UsageInfo(
        inputTokens = o.optInt("inputTokens", 0),
        cachedInputTokens = o.optInt("cachedInputTokens", 0),
        outputTokens = o.optInt("outputTokens", 0),
        costUsd = o.optDouble("costUsd", 0.0)
    )

    private fun remapOffset(map: IntArray, value: Int): Int {
        if (map.isEmpty()) return value.coerceAtLeast(0)
        return map[value.coerceIn(0, map.lastIndex)]
    }

    /**
     * Safety net for OCR models that still copy a purely physical end-of-line split such as
     * "кон-\nцентрации". Real hyphenated words that the model already returned on one logical
     * line are untouched.
     */
    private fun normalizeHyphenatedLineBreaks(source: String): NormalizedText {
        val remove = BooleanArray(source.length)
        var i = 1
        while (i < source.length - 1) {
            val c = source[i]
            if ((c == '-' || c == '‐' || c == '‑') && source[i - 1].isLetterOrDigit()) {
                var j = i + 1
                while (j < source.length && (source[j] == ' ' || source[j] == '\t')) j++
                if (j < source.length && source[j] == '\r') j++
                if (j < source.length && source[j] == '\n') {
                    var k = j + 1
                    while (k < source.length && (source[k] == ' ' || source[k] == '\t')) k++
                    if (k < source.length && source[k].isLetterOrDigit()) {
                        for (x in i until k) remove[x] = true
                        i = k
                        continue
                    }
                }
            }
            i++
        }
        if (remove.none { it }) return NormalizedText(source, IntArray(source.length + 1) { it })

        val out = StringBuilder(source.length)
        val map = IntArray(source.length + 1)
        var dst = 0
        for (src in source.indices) {
            map[src] = dst
            if (!remove[src]) {
                out.append(source[src])
                dst++
            }
        }
        map[source.length] = dst
        return NormalizedText(out.toString(), map)
    }

    private fun optimizeForUpload(file: File): ByteArray {
        require(file.exists()) { "Файл страницы не найден: ${file.name}" }

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "Не удалось прочитать ${file.name}" }

        val maxSide = 2400
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeFile(file.absolutePath, options)
            ?: error("Не удалось подготовить ${file.name}")

        val oriented = applyExifOrientation(decoded, file)
        val largest = max(oriented.width, oriented.height)
        val scaled = if (largest > maxSide) {
            val factor = maxSide.toFloat() / largest.toFloat()
            Bitmap.createScaledBitmap(
                oriented,
                (oriented.width * factor).roundToInt().coerceAtLeast(1),
                (oriented.height * factor).roundToInt().coerceAtLeast(1),
                true
            )
        } else oriented

        val first = ByteArrayOutputStream()
        // Preserve faint handwriting when the existing upload size budget allows it.
        // Re-encode rather than upload raw JPEG metadata (EXIF remains local).
        scaled.compress(Bitmap.CompressFormat.JPEG, 92, first)
        var bytes = first.toByteArray()
        if (bytes.size > 1_500_000) {
            val second = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 85, second)
            bytes = second.toByteArray()
        }
        if (bytes.size > 1_500_000) {
            val third = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 76, third)
            bytes = third.toByteArray()
        }

        if (scaled !== oriented) scaled.recycle()
        if (oriented !== decoded) oriented.recycle()
        decoded.recycle()
        return bytes
    }

    private fun applyExifOrientation(bitmap: Bitmap, file: File): Bitmap {
        val orientation = runCatching {
            ExifInterface(file.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { matrix.setRotate(90f); matrix.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> { matrix.setRotate(-90f); matrix.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(-90f)
            else -> return bitmap
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }
}

