package ru.studynotes.sfu.model

import org.json.JSONObject

/** Metadata about the last actual OCR response, not the current health settings. */
data class OcrDiagnostics(
    val operationId: String,
    val backendUrl: String,
    val model: String,
    val visualReview: String,
    val scienceReview: String,
    val sameAsPrevious: Boolean?,
    val seconds: Int,
    val strategy: String = ""
) {
    fun reviewLabel(): String = when (visualReview) {
        "reviewed" -> "Выполнена"
        "review_failed" -> "Ошибка — оставлен первый результат"
        "review_loss" -> "Возможная потеря текста — оставлен первый результат"
        "review_rejected" -> "Результат отклонён — оставлен первый результат"
        "review_incomplete" -> "Не завершена — оставлен первый результат"
        "skipped_after_retry" -> "Пропущена после повторной проверки полноты"
        "not_requested" -> "Выключена на сервере"
        "not_eligible" -> "Не применена к этому запросу"
        else -> "Сервер не сообщил"
    }
    fun scienceLabel(): String = when (scienceReview) {
        "applied" -> "Уточнение внесено"
        "confirmed_existing" -> "Подтверждено"
        "no_eligible_fragment" -> "Не найдено подходящих сомнительных фрагментов"
        "no_usable_source" -> "Не найден подходящий источник"
        "lookup_failed", "review_failed" -> "Ошибка проверки"
        "unresolved" -> "Не удалось уточнить"
        else -> "Сервер не сообщил"
    }

    fun toJson(): JSONObject = JSONObject().put("operationId", operationId)
        .put("backendUrl", backendUrl).put("model", model)
        .put("visualReview", visualReview).put("scienceReview", scienceReview)
        .put("sameAsPrevious", sameAsPrevious ?: JSONObject.NULL).put("seconds", seconds).apply {
            if (strategy.isNotBlank()) put("strategy", strategy)
        }

    companion object {
        fun fromJson(o: JSONObject?): OcrDiagnostics? {
            if (o == null || o.optString("operationId").isBlank()) return null
            return OcrDiagnostics(o.optString("operationId"), o.optString("backendUrl"),
                o.optString("model"), o.optString("visualReview"), o.optString("scienceReview"),
                if (o.isNull("sameAsPrevious") || !o.has("sameAsPrevious")) null else o.optBoolean("sameAsPrevious"),
                o.optInt("seconds", 0).coerceAtLeast(0), o.optString("strategy"))
        }
    }
}

/** A green status requires the actual expected API schema, not just HTTP 200. */
data class BackendHealth(val version: String, val model: String, val mode: String) {
    companion object {
        fun parse(body: String): BackendHealth {
            val root = runCatching { JSONObject(body) }.getOrElse { error("Сервер вернул не JSON /health") }
            require(root.opt("ok") == true) { "Сервер не подтвердил готовность" }
            val version = root.opt("backend_version") as? String
            require(!version.isNullOrBlank()) { "Ответ не содержит версию backend" }
            return BackendHealth(version, root.optString("ocrModel").ifBlank { root.optString("model") },
                root.optString("ocrMode"))
        }
    }
}
