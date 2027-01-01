package ru.studynotes.sfu.ai.plan

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import java.util.Base64
import kotlin.math.roundToInt

internal data class PlanPhotoPayload(val jpeg: ByteArray, val width: Int, val height: Int, val quality: Int,
                                     val compact: Boolean) {
    fun dataUrl(): String = "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(jpeg)
    fun summary(): String = "Фото: ${width}×${height}, JPEG Q$quality, ${jpeg.size / 1024} КБ" +
        if (compact) " (компактная копия)" else " (обычная копия)"
}

/** Non-destructive transport encoding. The normal mode stays at Q94.
 * Compact retry tries moderate JPEG compression at the original decoded resolution
 * first; only if still above the target does it scale long dimensions to 3000 px.
 * No originals are overwritten; no crop or grayscale conversion.
 */
internal object PlanPhotoEncoder {
    const val COMPACT_TARGET_BYTES = 1_200_000

    private fun encode(bitmap: Bitmap, quality: Int, compact: Boolean): PlanPhotoPayload {
        val buffer = ByteArrayOutputStream()
        require(bitmap.compress(Bitmap.CompressFormat.JPEG, quality, buffer)) { "Не удалось подготовить фотографию." }
        return PlanPhotoPayload(buffer.toByteArray(), bitmap.width, bitmap.height, quality, compact)
    }
    fun prepare(bitmap: Bitmap, compact: Boolean): PlanPhotoPayload {
        if (!compact) return encode(bitmap, 94, false)
        var best: PlanPhotoPayload? = null
        fun consider(candidate: PlanPhotoPayload): Boolean {
            if (best == null || candidate.jpeg.size < best!!.jpeg.size) best = candidate
            return candidate.jpeg.size <= COMPACT_TARGET_BYTES
        }
        for (quality in listOf(90, 86, 82)) {
            val result = encode(bitmap, quality, true)
            if (consider(result)) return result
        }
        val longest = maxOf(bitmap.width, bitmap.height)
        if (longest > 3000) {
            val ratio = 3000.0 / longest
            val reduced = Bitmap.createScaledBitmap(bitmap, (bitmap.width * ratio).roundToInt().coerceAtLeast(1),
                (bitmap.height * ratio).roundToInt().coerceAtLeast(1), true)
            try {
                for (quality in listOf(88, 84, 80)) {
                    val result = encode(reduced, quality, true)
                    if (consider(result)) return result
                }
            } finally { if (reduced !== bitmap) reduced.recycle() }
        }
        // Target is best-effort, never degrade indefinitely or discard a legible page.
        return requireNotNull(best)
    }
}
