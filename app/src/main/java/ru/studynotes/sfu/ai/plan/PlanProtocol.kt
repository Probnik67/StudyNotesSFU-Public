package ru.studynotes.sfu.ai.plan

import org.json.JSONArray
import org.json.JSONObject
import ru.studynotes.sfu.model.PlanSource
import java.io.BufferedReader
import java.math.BigInteger
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.RSAPublicKeySpec
import java.util.Base64

internal object PlanProtocol {
    const val ISSUER = "https://auth.openai.com"
    const val RESOURCE = "https://api.openai.com/v1"
    const val DIRECT_SCOPE = "chatgpt.tokens.use.direct"
    const val SCOPES = "openid profile email offline_access resource.invoke chatgpt.tokens.use.direct"
    const val REGISTER = "dynamic_agent_client"
    const val CALLBACK = "/auth/callback"
    const val USAGE = "https://chatgpt.com/settings/usage"
    private val random = SecureRandom()

    fun nonce(): String = b64(ByteArray(32).also(random::nextBytes))
    private fun b64(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    fun challenge(verifier: String) = b64(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
    fun form(params: Map<String, String>): String = params.entries.joinToString("&") {
        URLEncoder.encode(it.key, "UTF-8") + "=" + URLEncoder.encode(it.value, "UTF-8")
    }
    fun equal(a: String, b: String) = MessageDigest.isEqual(a.toByteArray(), b.toByteArray())
    fun permits(scope: String): Boolean {
        val scopes = scope.split(Regex("\\s+")).toSet()
        return DIRECT_SCOPE in scopes && "resource.invoke" in scopes
    }

    data class Callback(val code: String, val clientId: String)
    fun callback(rawTarget: String, expectedState: String, previousClient: String?): Callback? {
        val uri = runCatching { URI(rawTarget) }.getOrNull() ?: return null
        if (uri.rawPath != CALLBACK || uri.isAbsolute || uri.rawQuery == null) return null
        val params = mutableMapOf<String, String>()
        for (part in uri.rawQuery.split("&")) {
            val kv = part.split("=", limit = 2)
            if (kv.size != 2) return null
            val key = runCatching { URLDecoder.decode(kv[0], "UTF-8") }.getOrNull() ?: return null
            val value = runCatching { URLDecoder.decode(kv[1], "UTF-8") }.getOrNull() ?: return null
            if (params.put(key, value) != null) return null
        }
        if (!equal(params["state"].orEmpty(), expectedState)) return null
        if (params.containsKey("error")) throw PlanException("Вход или разрешение отклонены.")
        val issued = params["client_id"] ?: previousClient ?: throw PlanException("OpenAI не вернул идентификатор приложения.")
        if (!issued.startsWith("oaiapp_") || (previousClient != null && previousClient != issued))
            throw PlanException("Неверный идентификатор приложения.")
        val code = params["code"]?.takeIf { it.isNotBlank() } ?: throw PlanException("OpenAI не вернул код входа.")
        return Callback(code, issued)
    }

    data class Identity(val subject: String, val email: String)
    /** Use only issuer-supplied keys, never token-supplied URLs. */
    fun verifyIdToken(token: String, jwks: JSONObject, clientId: String, nonce: String, now: Long): Identity {
        require(token.length <= 65_536) { "Некорректный ID-токен." }
        val fields = token.split('.')
        require(fields.size == 3 && nonce.isNotBlank()) { "Некорректный ID-токен." }
        val decoder = Base64.getUrlDecoder()
        val header = JSONObject(String(decoder.decode(fields[0]), Charsets.UTF_8))
        val kid = header.optString("kid")
        require(header.optString("alg") == "RS256" && kid.isNotBlank()) { "Неподдерживаемая подпись ID-токена." }
        val keys = jwks.getJSONArray("keys")
        val matching = (0 until keys.length()).map { keys.getJSONObject(it) }.filter { it.optString("kid") == kid }
        require(matching.size == 1) { "Ключ подписи OpenAI не найден." }
        val key = matching.single()
        require(key.optString("kty") == "RSA" && key.optString("alg", "RS256") == "RS256" && key.optString("use", "sig") == "sig")
        val n = BigInteger(1, decoder.decode(key.getString("n")))
        val e = BigInteger(1, decoder.decode(key.getString("e")))
        require(n.bitLength() >= 2048 && e >= BigInteger.valueOf(3) && e.bitLength() <= 31 && e.testBit(0))
        val signature = Signature.getInstance("SHA256withRSA")
        signature.initVerify(KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(n, e)))
        signature.update((fields[0] + "." + fields[1]).toByteArray(Charsets.US_ASCII))
        require(signature.verify(decoder.decode(fields[2]))) { "Подпись ID-токена не подтверждена." }
        val claims = JSONObject(String(decoder.decode(fields[1]), Charsets.UTF_8))
        val aud = when (val value = claims.opt("aud")) {
            is String -> listOf(value)
            is JSONArray -> (0 until value.length()).map { value.getString(it) }
            else -> emptyList()
        }
        require(claims.optString("iss") == ISSUER && clientId in aud &&
            (aud.size == 1 && !claims.has("azp") || claims.optString("azp") == clientId)) { "Неверный получатель ID-токена." }
        val iat = claims.getLong("iat")
        val exp = claims.getLong("exp")
        require(iat <= now + 5 && exp > now - 5 && exp > iat &&
            (!claims.has("nbf") || claims.getLong("nbf") <= now + 5) &&
            equal(claims.optString("nonce"), nonce)) { "Срок действия или nonce ID-токена не подтверждён." }
        val subject = claims.optString("sub")
        require(subject.isNotBlank()) { "Учетная запись не подтверждена." }
        return Identity(subject, if (claims.optBoolean("email_verified")) claims.optString("email") else "")
    }

    data class Model(val slug: String, val displayName: String)
    fun models(root: JSONObject): List<Model> {
        val arr = root.getJSONArray("models")
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            if (o.optString("visibility") != "list") return@mapNotNull null
            val slug = o.optString("slug")
            val name = o.optString("display_name")
            if (slug.isBlank() || name.isBlank()) null else Model(slug, name)
        }.distinctBy { it.slug }
    }

    fun request(model: String, text: String, imageDataUrl: String? = null, webSearch: Boolean = false): JSONObject {
        val content = JSONArray().put(JSONObject().put("type", "input_text").put("text", text))
        if (imageDataUrl != null) content.put(JSONObject().put("type", "input_image").put("image_url", imageDataUrl).put("detail", "high"))
        return JSONObject().put("model", model)
            .put("input", JSONArray().put(JSONObject().put("role", "user").put("content", content)))
            .put("store", false).put("stream", true).apply {
                if (webSearch) {
                    put("tools", JSONArray().put(JSONObject().put("type", "web_search")))
                    put("tool_choice", "required")
                }
            }
    }

    /** Safe diagnostic categories. Never show raw exception messages, URLs, headers or credentials. */
    fun networkFailure(error: java.io.IOException): String {
        val chain = generateSequence<Throwable>(error) { it.cause }.take(8).toList()
        return when {
            chain.any { it is javax.net.ssl.SSLPeerUnverifiedException || it is java.security.cert.CertificateException } ->
                "TLS: сертификат сервера не прошёл проверку"
            chain.any { it is javax.net.ssl.SSLHandshakeException } -> "TLS: не удалось установить защищённое соединение"
            chain.any { it is javax.net.ssl.SSLException } -> "TLS: ошибка защищённого соединения"
            chain.any { it is java.net.UnknownHostException } -> "DNS: имя сервера не разрешается"
            chain.any { it is java.net.SocketTimeoutException } -> "TIMEOUT: сервер не ответил вовремя"
            chain.any { it is java.net.NoRouteToHostException } -> "NETWORK: отсутствует маршрут к серверу"
            chain.any { it is java.net.ConnectException } -> "CONNECT: не удалось соединиться с сервером"
            chain.any { it is java.io.EOFException } -> "EOF: соединение прервано"
            chain.any { it is java.net.ProtocolException } -> "HTTP: ошибка протокола"
            chain.any { it is java.net.SocketException } -> "SOCKET: сетевое соединение прервано"
            else -> "IO: не удалось получить ответ сервера"
        }
    }

    private fun safeCode(s: String) = s.takeIf { it.matches(Regex("[A-Za-z0-9_.-]{1,120}")) }.orEmpty()
    fun apiError(status: Int?, body: JSONObject?, requestId: String = ""): PlanException {
        val nested = body?.optJSONObject("error")
        val code = safeCode(nested?.optString("code").orEmpty().ifBlank { body?.optString("code").orEmpty() }.ifBlank { body?.optString("error").orEmpty() })
        val message = when (code) {
            "subscription_sharing_usage_limit_exceeded" -> "Достигнут лимит ChatGPT. Проверь «Управление лимитом». "
            "subscription_sharing_user_not_eligible" -> "Использование подписки недоступно для этой учетной записи."
            "subscription_sharing_usage_unavailable" -> "Не удалось проверить доступный лимит. Попробуй позже."
            "subscription_sharing_unsupported_capability" -> "Выбранная модель или формат запроса не поддерживается."
            "chatpass_v2_scope_not_authorized", "chatpass_v2_invalid_authorization_context" -> "Не подтверждено разрешение использовать подписку."
            "invalid_grant", "invalid_refresh_token", "token_expired", "refresh_token_expired", "refresh_token_invalidated", "refresh_token_reused" -> "Сессия истекла. Выполни вход снова."
            else -> when (status) {
                401 -> "OpenAI не подтвердил авторизацию."
                403 -> "OpenAI отклонил запрос (разрешения, доступность или регион)."
                429 -> "Достигнут лимит запросов. Проверь настройки использования."
                503 -> "Сервис сейчас недоступен. Попробуй позже."
                else -> "OpenAI не завершил запрос."
            }
        }
        return PlanException(listOf(message, status?.let { "HTTP $it" }.orEmpty(), code,
            safeCode(requestId).let { if (it.isBlank()) "" else "Request ID: $it" }).filter { it.isNotBlank() }.joinToString(" · "), code)
    }

    data class Response(val text: String, val inputTokens: Long? = null, val outputTokens: Long? = null,
                        val searched: Boolean = false, val sources: List<PlanSource> = emptyList(),
                        val searchCalls: Int = 0)

    /** Accumulate actual provider events as well as terminal metadata; never trust links in generated prose. */
    private class SearchEvidence {
        val calls = mutableSetOf<String>()
        val sources = mutableListOf<PlanSource>()
        fun search(id: String) { calls.add(id.ifBlank { "unidentified" }) }
        fun annotation(a: JSONObject?) {
            if (a?.optString("type") == "url_citation")
                PlanSource.parse(a.optString("title"), a.optString("url"))?.let { sources.add(it) }
        }
        fun item(item: JSONObject?) {
            if (item == null) return
            if (item.optString("type") == "web_search_call" && item.optString("status") == "completed")
                search(item.optString("id"))
            val parts = item.optJSONArray("content") ?: return
            for (j in 0 until parts.length()) {
                val annotations = parts.optJSONObject(j)?.optJSONArray("annotations") ?: continue
                for (k in 0 until annotations.length()) annotation(annotations.optJSONObject(k))
            }
        }
        fun count(): Int = if (calls.size > 1 && "unidentified" in calls) calls.size - 1 else calls.size
    }

    private fun responseMetadata(text: String, response: JSONObject?, evidence: SearchEvidence): Response {
        val usage = response?.optJSONObject("usage")
        val items = response?.optJSONArray("output") ?: JSONArray()
        for (i in 0 until items.length()) evidence.item(items.optJSONObject(i))
        return Response(text, usage?.optLong("input_tokens", -1)?.takeIf { it >= 0 },
            usage?.optLong("output_tokens", -1)?.takeIf { it >= 0 }, evidence.calls.isNotEmpty(),
            evidence.sources.distinctBy { it.url }.take(30), evidence.count())
    }

    /** Only explicit unreadable markers are eligible for replacement. */
    val unreadable = Regex("""\[неразборчиво[^\]\n]*\]""", RegexOption.IGNORE_CASE)
    data class Target(val id: Int, val range: IntRange, val context: String)
    fun targets(page: String): List<Target> = unreadable.findAll(page).take(8).mapIndexed { i, match ->
        Target(i + 1, match.range, page.substring((match.range.first - 90).coerceAtLeast(0),
            (match.range.last + 91).coerceAtMost(page.length)))
    }.toList()

    fun applyReview(page: String, targets: List<Target>, answer: String): Pair<String, Int> {
        val entries = runCatching { JSONObject(answer).getJSONArray("replacements") }.getOrNull()
            ?: return page to 0
        if (entries.length() > targets.size) return page to 0
        val replacements = mutableMapOf<Int, String>()
        val seen = mutableSetOf<Int>()
        for (i in 0 until entries.length()) {
            val entry = entries.optJSONObject(i) ?: return page to 0
            val id = entry.optInt("id", -1)
            if (!seen.add(id) || targets.none { it.id == id }) return page to 0
            val value = entry.opt("text") as? String ?: return page to 0
            if (value.isNotBlank() && value.length <= 80 && value.none { it.isISOControl() } &&
                !value.contains("[") && !value.contains("]")) replacements[id] = value.trim()
        }
        var result = page
        for (target in targets.asReversed()) {
            val value = replacements[target.id] ?: continue
            result = result.replaceRange(target.range, value)
        }
        return result to replacements.size
    }

    data class TextEdit(val line: Int, val old: String, val newText: String)
    data class FullReview(val text: String, val edits: List<TextEdit>, val unresolved: List<String>,
                          val layoutJoins: List<OcrLayout.Join>? = null)

    /** The model checks every line. Only unique literal, bounded substitutions survive.
     * Invalid, overlapping or ambiguous edits reject the complete review, keeping the first reading.
     * Line layout and any untouched text stay byte-for-byte unchanged.
     */
    fun applyFullReview(page: String, answer: String): FullReview? {
        val root = runCatching { JSONObject(answer) }.getOrNull() ?: return null
        val entries = root.optJSONArray("edits") ?: return null
        if (entries.length() > 40) return null
        val lines = page.split('\n').toMutableList()
        val accepted = mutableListOf<TextEdit>()
        val spans = mutableMapOf<Int, MutableList<IntRange>>()
        for (i in 0 until entries.length()) {
            val entry = entries.optJSONObject(i) ?: return null
            val n = entry.optInt("line", -1)
            val old = entry.opt("old") as? String ?: return null
            val newText = entry.opt("new") as? String ?: return null
            if (n !in 1..lines.size || entry.optString("basis") != "photo" ||
                old.isBlank() || newText.isBlank() || old.length > 180 || newText.length > 200 ||
                newText.length > old.length + 70 || old.length > newText.length + 70 ||
                old.any { it.isISOControl() } || newText.any { it.isISOControl() } || old == newText) return null
            val line = lines[n-1]
            val start = line.indexOf(old)
            if (start < 0 || line.indexOf(old, start+1) >= 0) return null
            val range = start until (start+old.length)
            val existing = spans.getOrPut(n) { mutableListOf() }
            if (existing.any { it.first <= range.last && range.first <= it.last }) return null
            existing.add(range)
            accepted.add(TextEdit(n, old, newText))
        }
        // Every offset is calculated against the original. Apply right-to-left per line.
        accepted.groupBy { it.line }.forEach { (n, changes) ->
            val original = lines[n-1]
            var line = original
            changes.sortedByDescending { original.indexOf(it.old) }.forEach {
                val start = original.indexOf(it.old)
                line = line.replaceRange(start, start+it.old.length, it.newText)
            }
            lines[n-1] = line
        }
        val warnings = root.optJSONArray("unresolved") ?: JSONArray()
        val unresolved = (0 until minOf(warnings.length(),40)).mapNotNull { i ->
            (warnings.opt(i) as? String)?.trim()?.take(250)?.takeIf { it.isNotBlank() }
        }
        val audited = lines.joinToString("\n")
        return FullReview(audited, accepted, unresolved, OcrLayout.parseJoins(audited, root.optJSONArray("joins")))
    }

    /** Consume SSE until the documented successful terminal event; never accept partial output. */
    fun readResponse(reader: BufferedReader, requestId: String = "", checkActive: () -> Unit = {}): String =
        readDetailedResponse(reader, requestId, checkActive).text

    fun readDetailedResponse(reader: BufferedReader, requestId: String = "", checkActive: () -> Unit = {},
                             onLine: () -> Unit = {}): Response {
        val output = StringBuilder()
        val data = StringBuilder()
        var terminal: JSONObject? = null
        val evidence = SearchEvidence()
        fun handle(): Boolean {
            if (data.isEmpty()) return false
            val event = data.toString(); data.setLength(0)
            if (event == "[DONE]") return false
            val obj = JSONObject(event)
            when (obj.optString("type")) {
                "response.output_text.delta" -> {
                    output.append(obj.optString("delta"))
                    require(output.length <= 300_000) { "Слишком длинный ответ." }
                }
                "response.web_search_call.completed" -> evidence.search(obj.optString("item_id"))
                "response.output_item.done" -> evidence.item(obj.optJSONObject("item"))
                "response.output_text.annotation.added" -> evidence.annotation(obj.optJSONObject("annotation"))
                "response.completed" -> {
                    val response = obj.optJSONObject("response")
                    if (response != null && response.has("status") && response.optString("status") != "completed")
                        throw PlanException("Ответ не завершен.")
                    terminal = response
                    return true
                }
                "response.failed", "response.incomplete", "error" ->
                    throw apiError(null, obj.optJSONObject("response") ?: obj, requestId)
                "response.refusal.delta", "response.refusal.done" -> throw PlanException("Модель не вернула распознанный текст.")
            }
            return false
        }
        while (true) {
            checkActive()
            val line = reader.readLine() ?: break
            onLine()
            if (line.isBlank()) {
                if (handle()) return responseMetadata(output.toString().trim().takeIf { it.isNotBlank() } ?: throw PlanException("Пустой ответ модели."), terminal, evidence)
            } else if (line.startsWith("data:")) {
                if (data.isNotEmpty()) data.append('\n')
                data.append(line.removePrefix("data:").removePrefix(" "))
                require(data.length <= 1_000_000) { "Слишком большой фрагмент ответа." }
            }
        }
        if (handle() && output.isNotBlank()) return responseMetadata(output.toString().trim(), terminal, evidence)
        throw PlanException("Соединение прервано до response.completed. Черновик не изменен.", "stream_interrupted")
    }
}

internal class PlanException(message: String, val code: String = "") : Exception(message)

