package ru.studynotes.sfu.ai.plan

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.util.Base64

class PlanProtocolTest {
    @Test fun networkDiagnosticDoesNotRevealExceptionMessages() {
        val secret = "sensitive-access-token-example"
        val dns = PlanProtocol.networkFailure(java.net.UnknownHostException(secret))
        assertTrue(dns.startsWith("DNS:"))
        assertFalse(dns.contains(secret))
        val tls = PlanProtocol.networkFailure(javax.net.ssl.SSLHandshakeException(secret))
        assertTrue(tls.startsWith("TLS:"))
        assertFalse(tls.contains(secret))
        assertTrue(PlanProtocol.networkFailure(java.net.SocketTimeoutException(secret)).startsWith("TIMEOUT:"))
        val wrapped = java.io.IOException(secret, java.net.ConnectException(secret))
        assertTrue(PlanProtocol.networkFailure(wrapped).startsWith("CONNECT:"))
        assertFalse(PlanProtocol.networkFailure(wrapped).contains(secret))
    }

    @Test fun pkceAndScopes() {
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
            PlanProtocol.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"))
        assertTrue(PlanProtocol.permits(PlanProtocol.SCOPES))
        assertFalse(PlanProtocol.permits("openid resource.invoke"))
        assertFalse(PlanProtocol.permits("chatgpt.tokens.use.direct"))
        assertNotEquals(PlanProtocol.nonce(), PlanProtocol.nonce())
    }
    @Test fun callbackRequiresStateAndIssuedClient() {
        val path = "/auth/callback?state=good&code=secret-code&client_id=oaiapp_123"
        assertEquals(PlanProtocol.Callback("secret-code","oaiapp_123"),PlanProtocol.callback(path,"good",null))
        assertNull(PlanProtocol.callback(path,"bad",null))
        assertNull(PlanProtocol.callback(path+"&state=good","good",null))
        assertNull(PlanProtocol.callback("https://example.test"+path,"good",null))
        assertTrue(runCatching{PlanProtocol.callback(path,"good","oaiapp_other")}.isFailure)
        assertTrue(runCatching{PlanProtocol.callback("/auth/callback?state=good&code=x","good",null)}.isFailure)
        assertEquals("oaiapp_123",PlanProtocol.callback("/auth/callback?state=good&code=x","good","oaiapp_123")?.clientId)
    }
    @Test fun restrictedRequestPayload() {
        val r=PlanProtocol.request("model-slug","Read", "data:image/jpeg;base64,abc")
        assertEquals(setOf("model","input","store","stream"),r.keys().asSequence().toSet())
        assertFalse(r.getBoolean("store")); assertTrue(r.getBoolean("stream"))
        val content=r.getJSONArray("input").getJSONObject(0).getJSONArray("content")
        assertEquals("input_image",content.getJSONObject(1).getString("type"))
        assertEquals("high",content.getJSONObject(1).getString("detail"))
    }
    @Test fun webSearchOnlyWhenRequested() {
        assertFalse(PlanProtocol.request("m", "text").has("tools"))
        val r = PlanProtocol.request("m", "text", webSearch = true)
        assertEquals("web_search", r.getJSONArray("tools").getJSONObject(0).getString("type"))
        assertEquals("required", r.getString("tool_choice"))
        assertFalse(r.getBoolean("store"))
        assertEquals(1, r.getJSONArray("input").getJSONObject(0).getJSONArray("content").length())
    }

    @Test fun reviewOnlyReplacesUnclearMarkers() {
        val page = "Cu(OH)₂ + [неразборчиво] → комплекс\nК.ч. — [неразборчиво]"
        val targets = PlanProtocol.targets(page)
        assertEquals(2, targets.size)
        val (result, count) = PlanProtocol.applyReview(page, targets, """{"replacements":[{"id":2,"text":"4"},{"id":1,"text":"NH₃"}]}""")
        assertEquals(2, count)
        assertEquals("Cu(OH)₂ + NH₃ → комплекс\nК.ч. — 4", result)
        assertEquals(page to 0, PlanProtocol.applyReview(page, targets, """{"replacements":[{"id":3,"text":"bad"}]}"""))
        assertEquals(page to 0, PlanProtocol.applyReview(page, targets, """{"replacements":[{"id":1,"text":"A"},{"id":1,"text":"B"}]}"""))
        assertEquals(page to 0, PlanProtocol.applyReview(page, targets, "Полностью новый текст"))
    }

    @Test fun detailedResponseUsesActualSearchAndUsage() {
        val delta = """data: {"type":"response.output_text.delta","delta":"Проверено"}""" + "\n\n"
        val done = """data: {"type":"response.completed","response":{"status":"completed","usage":{"input_tokens":123,"output_tokens":45},"output":[{"type":"web_search_call","status":"completed"},{"type":"message","content":[{"type":"output_text","annotations":[{"type":"url_citation","url":"https://example.org/article","title":"Article"},{"type":"url_citation","url":"javascript:alert(1)","title":"bad"}]}]}]}}""" + "\n\n"
        val response = PlanProtocol.readDetailedResponse((delta + done).reader().buffered())
        assertEquals("Проверено", response.text)
        assertEquals(123L, response.inputTokens)
        assertEquals(45L, response.outputTokens)
        assertTrue(response.searched)
        assertEquals(listOf("https://example.org/article"), response.sources.map { it.url })
        val noSearch = PlanProtocol.readDetailedResponse((delta + """data: {"type":"response.completed","response":{"status":"completed"}}""" + "\n\n").reader().buffered())
        assertFalse(noSearch.searched)
        assertNull(noSearch.inputTokens)
    }
    @Test fun fullAuditCorrectsConfidentMistakesWithoutChangingOtherLines() {
        val page = "BiJ₃ + KJ → K₃[BiJ₆]\n    фиолет. раствор\nК.ч. — 6"
        val answer = """{"edits":[{"line":2,"old":"фиолет.","new":"оранж.","basis":"photo"}],"unresolved":[]}"""
        val result = PlanProtocol.applyFullReview(page, answer)!!
        assertEquals("BiJ₃ + KJ → K₃[BiJ₆]\n    оранж. раствор\nК.ч. — 6", result.text)
        assertEquals(1, result.edits.size)
        assertEquals(page, PlanProtocol.applyFullReview(page, """{"edits":[]}""")!!.text)
        assertNull(PlanProtocol.applyFullReview(page, """{"edits":[{"line":2,"old":"фиолет.","new":"оранж.","basis":"science"}]}"""))
        assertNull(PlanProtocol.applyFullReview(page, """{"edits":[{"line":2,"old":"не существует","new":"оранж.","basis":"photo"}]}"""))
        assertNull(PlanProtocol.applyFullReview(page, """{"edits":[{"line":2,"old":"фиолет.","new":"оранж.","basis":"photo"},{"line":2,"old":"фиолет. раствор","new":"другой раствор","basis":"photo"}]}"""))
        assertNull(PlanProtocol.applyFullReview("да да", """{"edits":[{"line":1,"old":"да","new":"нет","basis":"photo"}]}"""))
    }

    @Test fun streamSearchEvidenceSurvivesEmptyTerminalOutputAndDeduplicates() {
        val events = listOf(
            """{"type":"response.web_search_call.completed","item_id":"ws_1"}""",
            """{"type":"response.output_item.done","item":{"type":"web_search_call","status":"completed","id":"ws_1"}}""",
            """{"type":"response.output_text.annotation.added","annotation":{"type":"url_citation","url":"https://example.org/fact","title":"Fact"}}""",
            """{"type":"response.output_text.delta","delta":"Checked"}""",
            """{"type":"response.completed","response":{"status":"completed"}}"""
        ).joinToString("") { "data: $it\n\n" }
        val result = PlanProtocol.readDetailedResponse(events.reader().buffered())
        assertTrue(result.searched)
        assertEquals(1, result.searchCalls)
        assertEquals("https://example.org/fact", result.sources.single().url)
    }
    @Test fun onlyVisibleModels() {
        val models=PlanProtocol.models(JSONObject("""{"models":[{"slug":"good","display_name":"Good","visibility":"list"},{"slug":"hidden","display_name":"Hidden","visibility":"hidden"}]}"""))
        assertEquals(listOf(PlanProtocol.Model("good","Good")),models)
    }
    @Test fun streamingRequiresCompletion() {
        val delta="""data: {"type":"response.output_text.delta","delta":"строка"}"""+"\n\n"
        val completed="""data: {"type":"response.completed","response":{"status":"completed"}}"""+"\n\n"
        assertEquals("строка",PlanProtocol.readResponse((delta+completed).reader().buffered()))
        assertTrue(runCatching{PlanProtocol.readResponse(delta.reader().buffered())}.isFailure)
        assertTrue(runCatching{PlanProtocol.readResponse(completed.reader().buffered())}.isFailure)
        val failed="""data: {"type":"response.failed","response":{"error":{"code":"subscription_sharing_usage_limit_exceeded"}}}"""+"\n\n"
        val e=runCatching{PlanProtocol.readResponse((delta+failed).reader().buffered())}.exceptionOrNull() as PlanException
        assertEquals("subscription_sharing_usage_limit_exceeded",e.code)
        assertFalse(e.message!!.contains("строка"))
    }
    @Test fun signedIdTokenVerifiesIssuerAudienceNonceAndSignature() {
        val pair=KeyPairGenerator.getInstance("RSA").apply{initialize(2048)}.generateKeyPair()
        val key=pair.public as RSAPublicKey
        fun b64(bytes:ByteArray)=Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        val jwks=JSONObject().put("keys",JSONArray().put(JSONObject().put("kid","test").put("kty","RSA").put("alg","RS256")
            .put("n",b64(key.modulus.toByteArray())).put("e",b64(key.publicExponent.toByteArray()))))
        val claims=JSONObject().put("iss",PlanProtocol.ISSUER).put("aud","oaiapp_test").put("nonce","n")
            .put("sub","subject").put("iat",1000).put("exp",2000)
        val head=b64("""{"alg":"RS256","kid":"test"}""".toByteArray())
        val content=head+"."+b64(claims.toString().toByteArray())
        val sig=Signature.getInstance("SHA256withRSA").apply{initSign(pair.private);update(content.toByteArray())}.sign()
        val token=content+"."+b64(sig)
        assertEquals("subject",PlanProtocol.verifyIdToken(token,jwks,"oaiapp_test","n",1500).subject)
        assertTrue(runCatching{PlanProtocol.verifyIdToken(token,jwks,"oaiapp_test","wrong",1500)}.isFailure)
        assertTrue(runCatching{PlanProtocol.verifyIdToken(token,jwks,"other","n",1500)}.isFailure)
        assertTrue(runCatching{PlanProtocol.verifyIdToken(token,jwks,"oaiapp_test","n",2100)}.isFailure)
        sig[0]=(sig[0].toInt() xor 1).toByte()
        assertTrue(runCatching{PlanProtocol.verifyIdToken(content+"."+b64(sig),jwks,"oaiapp_test","n",1500)}.isFailure)
    }
}

