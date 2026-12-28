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
