package com.metagemini.live.hermes

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class HermesBridgeClientTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `normalize strips whitespace and trailing slashes`() {
        assertEquals("https://bridge.example", HermesBridgeUrls.normalize("  https://bridge.example/  "))
        assertEquals("http://bridge.example/hermes", HermesBridgeUrls.normalize("http://bridge.example/hermes///"))
        assertEquals("", HermesBridgeUrls.normalize("   "))
        assertEquals("", HermesBridgeUrls.normalize(null))
    }

    @Test
    fun `bridge is enabled only for valid http or https URLs`() {
        assertFalse(HermesBridgeUrls.isEnabled(""))
        assertFalse(HermesBridgeUrls.isEnabled("bridge.example"))
        assertFalse(HermesBridgeUrls.isEnabled("ftp://bridge.example"))
        assertFalse(HermesBridgeUrls.isEnabled("https://"))
        assertTrue(HermesBridgeUrls.isEnabled("https://bridge.example/"))
        assertTrue(HermesBridgeUrls.isEnabled("http://bridge.example:8787"))
    }

    @Test
    fun `askHermes posts JSON to normalized URL and forwards bearer token`() {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"task_id":"t1","status":"done","result":"42","elapsed_s":1.2}"""),
        )
        val client = HermesBridgeClient()
        val baseUrl = server.url("/hermes/").toString()

        val response = client.askHermes(baseUrl, "secret-token", "What is 6 times 7?")
        val recorded = server.takeRequest(2, TimeUnit.SECONDS)!!

        assertEquals("POST", recorded.method)
        assertEquals("/hermes/tools/ask_hermes", recorded.path)
        assertEquals("Bearer secret-token", recorded.getHeader("Authorization"))
        assertEquals("application/json", recorded.getHeader("Content-Type")?.substringBefore(";"))
        assertEquals("What is 6 times 7?", JSONObject(recorded.body.readUtf8()).getString("request"))
        assertEquals("done", response.getString("status"))
        assertEquals("42", response.getString("result"))
        assertEquals("t1", response.getString("task_id"))
        client.release()
    }

    @Test
    fun `steer and cancel hit the matching endpoints without auth when token is blank`() {
        server.enqueue(MockResponse().setBody("""{"status":"steered"}"""))
        server.enqueue(MockResponse().setBody("""{"status":"cancelled"}"""))
        val client = HermesBridgeClient()
        val baseUrl = server.url("/").toString()

        val steered = client.steerHermes(baseUrl, "  ", "Use the shorter summary.")
        val cancelled = client.cancelHermes(baseUrl, null)

        val steerReq = server.takeRequest(2, TimeUnit.SECONDS)!!
        val cancelReq = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("/tools/steer_hermes", steerReq.path)
        assertEquals("Use the shorter summary.", JSONObject(steerReq.body.readUtf8()).getString("message"))
        assertNull(steerReq.getHeader("Authorization"))
        assertEquals("/tools/cancel_hermes", cancelReq.path)
        assertEquals("{}", cancelReq.body.readUtf8())
        assertNull(cancelReq.getHeader("Authorization"))
        assertEquals("steered", steered.getString("status"))
        assertEquals("cancelled", cancelled.getString("status"))
        client.release()
    }

    @Test
    fun `HTTP errors malformed JSON and timeouts become error objects`() {
        val client = HermesBridgeClient(
            connectTimeoutMs = 1_000,
            readTimeoutMs = 300,
            writeTimeoutMs = 1_000,
        )
        val baseUrl = server.url("/").toString()

        server.enqueue(MockResponse().setResponseCode(503).setBody("nope"))
        val httpError = client.askHermes(baseUrl, null, "hello")
        assertEquals("error", httpError.getString("status"))
        assertTrue(httpError.getString("error").contains("503"))

        server.enqueue(MockResponse().setResponseCode(200).setBody("not-json"))
        val malformed = client.askHermes(baseUrl, null, "hello")
        assertEquals("error", malformed.getString("status"))
        assertTrue(malformed.getString("error").contains("malformed JSON"))

        server.enqueue(
            MockResponse()
                .setBody("""{"status":"done"}""")
                .setBodyDelay(2, TimeUnit.SECONDS),
        )
        val timedOut = client.askHermes(baseUrl, null, "hello")
        assertEquals("error", timedOut.getString("status"))
        assertTrue(timedOut.getString("error").contains("timed out"))
        client.release()
    }

    @Test
    fun `cancelInFlight aborts a waiting request`() {
        server.enqueue(
            MockResponse()
                .setSocketPolicy(SocketPolicy.NO_RESPONSE),
        )
        val client = HermesBridgeClient(
            connectTimeoutMs = 1_000,
            readTimeoutMs = 10_000,
            writeTimeoutMs = 1_000,
        )
        val baseUrl = server.url("/").toString()
        lateinit var result: JSONObject
        val worker = thread {
            result = client.askHermes(baseUrl, "token", "long task")
        }
        assertTrue(server.takeRequest(2, TimeUnit.SECONDS) != null)
        client.cancelInFlight()
        worker.join(3_000)
        assertFalse(worker.isAlive)
        assertEquals("error", result.getString("status"))
        assertTrue(result.getString("error").contains("cancelled"))
        client.release()
    }

    @Test
    fun `invoke rejects blank ask and steer arguments`() {
        val client = HermesBridgeClient()
        val ask = client.invoke("https://bridge.example", null, "ask_hermes", """{"request":"  "}""")
        val steer = client.invoke("https://bridge.example", null, "steer_hermes", """{}""")
        assertEquals("error", ask.getString("status"))
        assertEquals("error", steer.getString("status"))
        client.release()
    }

    @Test
    fun `malformed tool args do not make an HTTP call`() {
        val client = HermesBridgeClient()
        val baseUrl = server.url("/").toString()
        val malformed = client.invoke(baseUrl, null, "ask_hermes", "not-json")
        val blank = client.invoke(baseUrl, null, "ask_hermes", """{"request":""}""")
        assertEquals("error", malformed.getString("status"))
        assertEquals("error", blank.getString("status"))
        assertEquals(0, server.requestCount)
        client.release()
    }

    @Test
    fun `non-2xx JSON body is forced to status error`() {
        val parsed = HermesBridgeClient.parseBridgeResponse(
            rawBody = """{"status":"ok","error":"nope"}""",
            httpCode = 503,
            successful = false,
        )
        assertEquals("error", parsed.getString("status"))
        assertEquals("nope", parsed.getString("error"))
    }

    @Test
    fun `redirects are disabled so token bearing POSTs are not replayed`() {
        server.enqueue(
            MockResponse()
                .setResponseCode(302)
                .addHeader("Location", server.url("/stolen").toString())
                .setBody("""{"status":"ok"}"""),
        )
        server.enqueue(MockResponse().setBody("""{"status":"done"}"""))
        val client = HermesBridgeClient()
        assertFalse(client.redirectsEnabled())

        val response = client.askHermes(server.url("/").toString(), "secret-token", "hello")
        assertEquals("error", response.getString("status"))
        assertEquals(1, server.requestCount)
        client.release()
    }

    @Test
    fun `cancelInFlight before call registration cancels immediately`() {
        val client = HermesBridgeClient()
        client.onBeforeCallRegistered = { client.cancelInFlight() }
        val result = client.askHermes(server.url("/").toString(), "token", "long task")
        assertEquals("error", result.getString("status"))
        assertTrue(result.getString("error").contains("cancelled"))
        assertEquals(0, server.requestCount)
        client.release()
    }

    @Test
    fun `oversized response bodies are rejected`() {
        server.enqueue(
            MockResponse().setBody("x".repeat(HermesBridgeClient.MAX_RESPONSE_BYTES + 8)),
        )
        val client = HermesBridgeClient()
        val response = client.askHermes(server.url("/").toString(), null, "hello")
        assertEquals("error", response.getString("status"))
        assertTrue(response.getString("error").contains("too large"))
        client.release()
    }
}
