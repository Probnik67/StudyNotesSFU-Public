package ru.studynotes.sfu.model

import org.json.JSONObject
import org.json.JSONArray

/** Metadata about the last actual OCR response, not the current health settings. */
data class OcrDiagnostics(
    val operationId: String,
    val backendUrl: String,
    val model: String,
    val visualReview: String,
    val scienceReview: String,
    val sameAsPrevious: Boolean?,
    val seconds: Int,
    val strategy: String = "",
    val pageReviewStatuses: List<String> = emptyList(),
    val backendVersion: String = "",
    val usage: OcrRecordedUsage? = null,
    val usageStages: List<OcrUsageStage> = emptyList(),
    val editsApplied: Int? = null,
    val editsSkipped: Int? = null,
    val planDetails: PlanOcrDetails? = null
) {
    fun reviewLabel(): String = when (visualReview) {
        "reviewed" -> "Выполнена"
        "review_partial" -> "Частично — часть исходного текста сохранена"
        "review_failed" -> "Ошибка — оставлен первый результат"
        "review_loss" -> "Возможная потеря текста — оставлен первый результат"
        "review_rejected" -> "Результат отклонён — оставлен первый результат"
        "review_incomplete" -> "Не завершена — оставлен первый результат"
        "skipped_after_retry" -> "Пропущена после повторной проверки полноты"
        "not_requested" -> "Выключена на сервере"
        "not_eligible" -> "Не применена к этому запросу"
        else -> "Сервер не сообщил"
    }
    fun pageReviewLabels(): List<String> = pageReviewStatuses.mapIndexed { i, status ->
        val label = when (status) {
            "reviewed" -> "перепроверена"
            "review_partial" -> "часть исправлений принята"
            "review_loss" -> "первое чтение: возможная потеря текста"
            "review_rejected" -> "первое чтение: проверка не прошла"
            "review_incomplete" -> "первое чтение: неполный ответ"
            "review_failed" -> "первое чтение: ошибка проверки"
            else -> "сервер не сообщил"
        }
        "Стр. ${i+1}: $label"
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

    /** Local diagnostic export; excludes account credentials, device IDs, paths and full note text. */
    fun copySummary(appVersion: String, ocrMode: String, warnings: List<String> = emptyList()): String = buildString {
        appendLine("StudyNotesSFU $appVersion — диагностика распознавания")
        appendLine("Режим: ${if (ocrMode == "chatgpt_plan") "ChatGPT (лимит аккаунта)" else ocrMode.ifBlank { "не указан" }}")
        appendLine("Модель: ${model.ifBlank { "не указана" }} · $seconds с")
        if (backendVersion.isNotBlank()) appendLine("Backend: $backendVersion")
        warnings.forEach { appendLine("Предупреждение: $it") }
        val plan = planDetails
        if (plan != null) {
            appendLine("Запросов модели: ${plan.requests}")
            if (plan.reportedRequests > 0) appendLine("Токены: вход ${plan.inputTokens} · выход ${plan.outputTokens} (данные ${plan.reportedRequests}/${plan.requests} запросов)")
            else appendLine("Данные о токенах не получены.")
            appendLine("Сверка: ${if (plan.fullReview) "полная" else "отмеченные места"} · ${plan.recheckedPages} стр. · статус: ${plan.reviewStatus}")
            appendLine("Заменено фрагментов: ${plan.textEdits}; уточнено отметок: ${plan.resolvedMarkers}; осталось: ${plan.remainingMarkers}; сомнительных мест: ${plan.unresolved}")
            plan.layoutJoins?.let {
                appendLine("Объединено переносов строк: $it · слов: ${plan.wordJoins ?: 0} · формул: ${plan.formulaJoins ?: 0}")
                plan.repeatedOperatorJoins?.let { count -> appendLine("Подтверждённых повторов математического знака при переносе: $count") }
            }
            appendLine("Научная проверка: ${plan.scienceStatus} · подсказки для ${plan.scienceUsedPages} стр.")
            appendLine("Веб-вызовы: ${plan.searchCalls?.toString() ?: "не сообщено"} · ссылки: ${plan.citationCount?.toString() ?: "не сообщено"}")
            if (plan.scienceError.isNotBlank()) appendLine("Ошибка научной проверки: ${plan.scienceError}")
            plan.reviewWarnings.forEach { appendLine(it) }
            plan.changes.forEach { appendLine("Стр. ${it.page}, строка ${it.line}: «${it.old}» → «${it.newText}»") }
            appendLine("Токены не равны процентам лимита.")
        } else {
            appendLine("Визуальная проверка: ${reviewLabel()}")
            pageReviewLabels().forEach { appendLine(it) }
            appendLine("Научная проверка: ${scienceLabel()}")
            editsApplied?.let { appendLine("Исправлений принято: $it; отклонено: ${editsSkipped ?: 0}") }
            usage?.let { appendLine("Вход: ${it.inputTokens} · кэш: ${it.cachedInputTokens} · выход: ${it.outputTokens} · стоимость API: ${it.costUsd} USD") }
            usageStages.forEach { appendLine("${it.label()}: ${it.usage.inputTokens}/${it.usage.outputTokens} токенов; ${it.usage.costUsd} USD") }
            if (strategy.isNotBlank()) appendLine("Стратегия: $strategy")
        }
    }.trimEnd()

    fun toJson(): JSONObject = JSONObject().put("operationId", operationId)
        .put("backendUrl", backendUrl).put("model", model)
        .put("visualReview", visualReview).put("scienceReview", scienceReview)
        .put("sameAsPrevious", sameAsPrevious ?: JSONObject.NULL).put("seconds", seconds).apply {
            if (backendVersion.isNotBlank()) put("backendVersion", backendVersion)
            usage?.let { put("usage", it.toJson()) }
            if (usageStages.isNotEmpty()) put("usageBreakdown", JSONArray().apply {
                usageStages.forEach { put(it.usage.toJson().put("stage", it.stage)) }
            })
            editsApplied?.let { put("editsApplied", it) }
            editsSkipped?.let { put("editsSkipped", it) }
            planDetails?.let { put("planDetails", it.toJson()) }
            if (strategy.isNotBlank()) put("strategy", strategy)
            if (pageReviewStatuses.isNotEmpty()) put("pageReviewStatuses", JSONArray(pageReviewStatuses))
        }

    companion object {
        fun readPageStatuses(array: JSONArray?): List<String> {
            if (array == null || array.length() !in 1..3) return emptyList()
            val allowed = setOf("reviewed", "review_partial", "review_loss", "review_rejected", "review_incomplete", "review_failed")
            return List(array.length()) { i -> array.optString(i).takeIf { it in allowed } ?: "unknown" }
        }

        fun fromJson(o: JSONObject?): OcrDiagnostics? {
            if (o == null || o.optString("operationId").isBlank()) return null
            return OcrDiagnostics(o.optString("operationId"), o.optString("backendUrl"),
                o.optString("model"), o.optString("visualReview"), o.optString("scienceReview"),
                if (o.isNull("sameAsPrevious") || !o.has("sameAsPrevious")) null else o.optBoolean("sameAsPrevious"),
                o.optInt("seconds", 0).coerceAtLeast(0), o.optString("strategy"),
                readPageStatuses(o.optJSONArray("pageReviewStatuses")), o.optString("backendVersion"),
                OcrRecordedUsage.fromJson(o.optJSONObject("usage")), OcrUsageStage.read(o.optJSONArray("usageBreakdown")),
                o.optInt("editsApplied",-1).takeIf { it >= 0 }, o.optInt("editsSkipped",-1).takeIf { it >= 0 },
                PlanOcrDetails.fromJson(o.optJSONObject("planDetails")))
        }
    }
}

/** A green status requires the actual expected API schema, not just HTTP 200. */
data class BackendHealth(val version: String, val model: String, val mode: String,
    val ocrApiVersion: Int = 0, val deploymentUrl: String = "") {
    fun supportsPaidOcr(): Boolean {
        val match = Regex("^([0-9]+)\\.([0-9]+)\\.([0-9]+)(?:-|$)").find(version) ?: return false
        val parts = match.groupValues.drop(1).map { it.toIntOrNull() ?: return false }
        return ocrApiVersion >= 2 && (parts[0] > 0 || parts[1] > 8 || parts[1] == 8 && parts[2] >= 72)
    }
    companion object {
        fun parse(body: String): BackendHealth {
            val root = runCatching { JSONObject(body) }.getOrElse { error("Сервер вернул не JSON /health") }
            require(root.opt("ok") == true) { "Сервер не подтвердил готовность" }
            val version = root.opt("backend_version") as? String
            require(!version.isNullOrBlank()) { "Ответ не содержит версию backend" }
            return BackendHealth(version, root.optString("ocrModel").ifBlank { root.optString("model") },
                root.optString("ocrMode"), root.optInt("ocrApiVersion"),
                root.optString("deploymentUrl").takeIf(::isProjectDeploymentUrl).orEmpty())
        }
    }
}

fun isProjectDeploymentUrl(url: String): Boolean =
    Regex("https://study-notes-sfu-backend-[a-z0-9-]+-study-notes-sfu\\.vercel\\.app").matches(url)

data class OcrRecordedUsage(val inputTokens: Long, val cachedInputTokens: Long,
    val outputTokens: Long, val costUsd: Double, val webSearchCalls: Int? = null) {
    fun toJson(): JSONObject = JSONObject().put("inputTokens", inputTokens)
        .put("cachedInputTokens",cachedInputTokens).put("outputTokens",outputTokens).put("costUsd",costUsd)
        .apply { webSearchCalls?.let { put("webSearchCalls",it) } }
    companion object {
        fun fromJson(o: JSONObject?): OcrRecordedUsage? {
            if (o == null || !o.has("costUsd")) return null
            val cost = o.optDouble("costUsd", Double.NaN)
            val input = o.optLong("inputTokens",-1)
            val cached = o.optLong("cachedInputTokens",-1)
            val output = o.optLong("outputTokens",-1)
            if (!cost.isFinite() || cost < 0 || input < 0 || cached < 0 || cached > input || output < 0) return null
            return OcrRecordedUsage(input,cached,output,cost,o.optInt("webSearchCalls",-1).takeIf { it >= 0 })
        }
    }
}
data class OcrUsageStage(val stage: String, val usage: OcrRecordedUsage) {
    fun label() = when(stage) {
        "first_read" -> "Первое чтение"
        "full_retry" -> "Повторное чтение"
        "visual_review" -> "Визуальная перепроверка"
        "fragment_review" -> "Проверка фрагментов"
        "web_lookup" -> "Научный поиск"
        "scientific_reread" -> "Научная перепроверка"
        else -> "Анализ"
    }
    companion object {
        fun read(a: JSONArray?): List<OcrUsageStage> = if (a == null) emptyList() else
            (0 until minOf(a.length(),8)).mapNotNull { i ->
                val o = a.optJSONObject(i) ?: return@mapNotNull null
                OcrRecordedUsage.fromJson(o)?.let { OcrUsageStage(o.optString("stage"),it) }
            }
    }
}


/** Subscription usage is deliberately separate from paid-API accounting. */
data class PlanSource(val title: String, val url: String) {
    companion object {
        fun parse(title: String, url: String): PlanSource? {
            val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return null
            if (uri.scheme != "https" || uri.host.isNullOrBlank() || uri.userInfo != null || url.length > 2000) return null
            return PlanSource(title.take(200).ifBlank { uri.host }, url)
        }
    }
}

data class PlanReviewChange(val page: Int, val line: Int, val old: String, val newText: String)

data class PlanOcrDetails(
    val requests: Int = 0, val reportedRequests: Int = 0,
    val inputTokens: Long = 0, val outputTokens: Long = 0,
    val recheckedPages: Int = 0, val resolvedMarkers: Int = 0,
    val remainingMarkers: Int = 0, val reviewStatus: String = "",
    val scienceStatus: String = "not_requested", val scienceText: String = "",
    val sources: List<PlanSource> = emptyList(),
    val fullReview: Boolean = false, val textEdits: Int = 0, val unresolved: Int = 0,
    val searchCalls: Int? = null, val citationCount: Int? = null, val scienceError: String = "",
    val scienceUsedPages: Int = 0, val changes: List<PlanReviewChange> = emptyList(),
    val reviewWarnings: List<String> = emptyList(),
    val layoutJoins: Int? = null, val wordJoins: Int? = null, val formulaJoins: Int? = null,
    val repeatedOperatorJoins: Int? = null
) {
    fun copyScienceReport(): String = buildString {
        appendLine("Научные подсказки (не доказательство содержания рукописи)")
        appendLine(scienceText)
        if (sources.isNotEmpty()) {
            appendLine()
            appendLine("Источники:")
            sources.forEachIndexed { index, source ->
                appendLine("${index + 1}. ${source.title} — ${source.url}")
            }
        }
    }.trimEnd()

    fun toJson(): JSONObject = JSONObject()
        .put("requests", requests).put("reportedRequests", reportedRequests)
        .put("inputTokens", inputTokens).put("outputTokens", outputTokens)
        .put("recheckedPages", recheckedPages).put("resolvedMarkers", resolvedMarkers)
        .put("remainingMarkers", remainingMarkers).put("reviewStatus", reviewStatus)
        .put("scienceStatus", scienceStatus).put("scienceText", scienceText)
        .put("fullReview", fullReview).put("textEdits", textEdits).put("unresolved", unresolved)
        .put("scienceUsedPages", scienceUsedPages).put("scienceError", scienceError)
        .put("reviewWarnings", JSONArray(reviewWarnings.take(30)))
        .apply {
            layoutJoins?.let { put("layoutJoins", it) }
            wordJoins?.let { put("wordJoins", it) }
            formulaJoins?.let { put("formulaJoins", it) }
            repeatedOperatorJoins?.let { put("repeatedOperatorJoins", it) }
        }
        .apply { searchCalls?.let { put("searchCalls", it) }; citationCount?.let { put("citationCount", it) } }
        .put("changes", JSONArray().apply {
            changes.take(30).forEach {
                put(JSONObject().put("page", it.page).put("line", it.line).put("old", it.old).put("new", it.newText))
            }
        })
        .put("sources", JSONArray().apply {
            sources.forEach { put(JSONObject().put("title", it.title).put("url", it.url)) }
        })
    companion object {
        fun fromJson(o: JSONObject?): PlanOcrDetails? {
            if (o == null) return null
            val requests = o.optInt("requests").coerceAtLeast(0)
            val a = o.optJSONArray("sources") ?: JSONArray()
            val changes = o.optJSONArray("changes") ?: JSONArray()
            val warnings = o.optJSONArray("reviewWarnings") ?: JSONArray()
            return PlanOcrDetails(requests, o.optInt("reportedRequests").coerceIn(0, requests),
                o.optLong("inputTokens").coerceAtLeast(0), o.optLong("outputTokens").coerceAtLeast(0),
                o.optInt("recheckedPages").coerceAtLeast(0), o.optInt("resolvedMarkers").coerceAtLeast(0),
                o.optInt("remainingMarkers").coerceAtLeast(0), o.optString("reviewStatus").take(150),
                o.optString("scienceStatus"), o.optString("scienceText").take(20_000),
                (0 until minOf(a.length(), 30)).mapNotNull { i ->
                    a.optJSONObject(i)?.let { PlanSource.parse(it.optString("title"), it.optString("url")) }
                }.distinctBy { it.url },
                o.optBoolean("fullReview"), o.optInt("textEdits").coerceAtLeast(0),
                o.optInt("unresolved").coerceAtLeast(0),
                o.optInt("searchCalls",-1).takeIf { it >= 0 }, o.optInt("citationCount",-1).takeIf { it >= 0 },
                o.optString("scienceError").take(350), o.optInt("scienceUsedPages").coerceAtLeast(0),
                (0 until minOf(changes.length(),30)).mapNotNull { i ->
                    val c = changes.optJSONObject(i) ?: return@mapNotNull null
                    val page = c.optInt("page"); val line = c.optInt("line")
                    val old = c.optString("old"); val new = c.optString("new")
                    if (page > 0 && line > 0 && old.isNotBlank() && new.isNotBlank())
                        PlanReviewChange(page, line, old.take(180), new.take(200)) else null
                }, (0 until minOf(warnings.length(),30)).mapNotNull { i ->
                    warnings.optString(i).take(280).takeIf { it.isNotBlank() }
                }, o.optInt("layoutJoins",-1).takeIf { it >= 0 },
                o.optInt("wordJoins",-1).takeIf { it >= 0 },
                o.optInt("formulaJoins",-1).takeIf { it >= 0 },
                o.optInt("repeatedOperatorJoins",-1).takeIf { it >= 0 })
        }
    }
}
