package com.metagemini.live.hermes

import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import org.json.JSONObject
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * HTTP client for a user-configured Hermes Tool Bridge.
 * Never logs request headers or bearer tokens.
 */
class HermesBridgeClient(
    connectTimeoutMs: Long = DEFAULT_CONNECT_TIMEOUT_MS,
    readTimeoutMs: Long = DEFAULT_READ_TIMEOUT_MS,
    writeTimeoutMs: Long = DEFAULT_WRITE_TIMEOUT_MS,
    private val httpClient: OkHttpClient = defaultClient(connectTimeoutMs, readTimeoutMs, writeTimeoutMs),
    private val cancelClient: OkHttpClient = defaultClient(
        connectTimeoutMs = BEST_EFFORT_CANCEL_TIMEOUT_MS,
        readTimeoutMs = BEST_EFFORT_CANCEL_TIMEOUT_MS,
        writeTimeoutMs = BEST_EFFORT_CANCEL_TIMEOUT_MS,
    ),
) {
    private val inFlight = ConcurrentHashMap.newKeySet<Call>()
    private val cancelEpoch = AtomicInteger(0)
    private val callLock = Any()

    @Volatile
    internal var onBeforeCallRegistered: (() -> Unit)? = null

    fun askHermes(baseUrl: String, bearerToken: String?, request: String): JSONObject {
        return post(
            client = httpClient,
            trackInFlight = true,
            baseUrl = baseUrl,
            bearerToken = bearerToken,
            toolName = TOOL_ASK_HERMES,
            body = JSONObject().put("request", request),
        )
    }

    fun steerHermes(baseUrl: String, bearerToken: String?, message: String): JSONObject {
        return post(
            client = httpClient,
            trackInFlight = true,
            baseUrl = baseUrl,
            bearerToken = bearerToken,
            toolName = TOOL_STEER_HERMES,
            body = JSONObject().put("message", message),
        )
    }

    fun cancelHermes(baseUrl: String, bearerToken: String?): JSONObject {
        return post(
            client = httpClient,
            trackInFlight = true,
            baseUrl = baseUrl,
            bearerToken = bearerToken,
            toolName = TOOL_CANCEL_HERMES,
            body = JSONObject(),
        )
    }

    fun cancelHermesBestEffort(baseUrl: String, bearerToken: String?): JSONObject {
        return post(
            client = cancelClient,
            trackInFlight = false,
            baseUrl = baseUrl,
            bearerToken = bearerToken,
            toolName = TOOL_CANCEL_HERMES,
            body = JSONObject(),
        )
    }

    fun invoke(
        baseUrl: String,
        bearerToken: String?,
        toolName: String,
        argsJson: String,
    ): JSONObject {
        val args = parseToolArgs(argsJson) ?: return errorResponse("Hermes tool arguments were malformed JSON.")
        return when (toolName) {
            TOOL_ASK_HERMES -> {
                val request = args.optString("request").trim()
                if (request.isEmpty()) {
                    errorResponse("ask_hermes requires a non-empty request.")
                } else {
                    askHermes(baseUrl, bearerToken, request)
                }
            }

            TOOL_STEER_HERMES -> {
                val message = args.optString("message").trim()
                if (message.isEmpty()) {
                    errorResponse("steer_hermes requires a non-empty message.")
                } else {
                    steerHermes(baseUrl, bearerToken, message)
                }
            }

            TOOL_CANCEL_HERMES -> cancelHermes(baseUrl, bearerToken)

            else -> errorResponse("Unsupported Hermes tool: $toolName")
        }
    }

    fun hasInFlight(): Boolean = inFlight.isNotEmpty()

    fun cancelInFlight() {
        val calls: List<Call>
        synchronized(callLock) {
            cancelEpoch.incrementAndGet()
            calls = inFlight.toList()
            inFlight.clear()
        }
        calls.forEach { call ->
            runCatching { call.cancel() }
        }
    }

    fun release() {
        cancelInFlight()
        httpClient.dispatcher.executorService.shutdown()
        httpClient.connectionPool.evictAll()
        cancelClient.dispatcher.executorService.shutdown()
        cancelClient.connectionPool.evictAll()
    }

    internal fun redirectsEnabled(): Boolean = httpClient.followRedirects || httpClient.followSslRedirects

    private fun post(
        client: OkHttpClient,
        trackInFlight: Boolean,
        baseUrl: String,
        bearerToken: String?,
        toolName: String,
        body: JSONObject,
    ): JSONObject {
        val epochAtStart = cancelEpoch.get()
        val endpoint = HermesBridgeUrls.endpoint(baseUrl, toolName)
            ?: return errorResponse("Hermes Bridge URL is missing or invalid.")

        val requestBuilder = Request.Builder()
            .url(endpoint)
            .post(body.toString().toRequestBody(JSON_MEDIA_TYPE))
            .header("Accept", "application/json")
            .header("Content-Type", "application/json")

        val token = bearerToken?.trim().orEmpty()
        if (token.isNotEmpty()) {
            requestBuilder.header("Authorization", "Bearer $token")
        }

        val call = client.newCall(requestBuilder.build())
        if (trackInFlight) {
            onBeforeCallRegistered?.invoke()
            if (registerTrackedCall(call, epochAtStart)) {
                return errorResponse("Hermes Bridge request was cancelled.")
            }
        }

        return try {
            call.execute().use { response ->
                val rawBody = readBodyCapped(response.body)
                    ?: return errorResponse("Hermes Bridge response was too large.")
                parseBridgeResponse(rawBody, response.code, response.isSuccessful)
            }
        } catch (timeout: InterruptedIOException) {
            if (call.isCanceled()) {
                errorResponse("Hermes Bridge request was cancelled.")
            } else {
                errorResponse("Hermes Bridge request timed out.")
            }
        } catch (io: IOException) {
            if (call.isCanceled()) {
                errorResponse("Hermes Bridge request was cancelled.")
            } else {
                errorResponse("Hermes Bridge network error: ${io.message ?: io.javaClass.simpleName}")
            }
        } catch (t: Throwable) {
            errorResponse("Hermes Bridge request failed: ${t.message ?: t.javaClass.simpleName}")
        } finally {
            if (trackInFlight) {
                inFlight -= call
            }
        }
    }

    /**
     * Registers [call] unless [cancelInFlight] ran after this request started.
     * Returns true when the call was cancelled immediately.
     */
    private fun registerTrackedCall(call: Call, epochAtStart: Int): Boolean {
        synchronized(callLock) {
            if (cancelEpoch.get() != epochAtStart) {
                call.cancel()
                return true
            }
            inFlight += call
        }
        return false
    }

    companion object {
        const val TOOL_ASK_HERMES = "ask_hermes"
        const val TOOL_STEER_HERMES = "steer_hermes"
        const val TOOL_CANCEL_HERMES = "cancel_hermes"

        const val DEFAULT_CONNECT_TIMEOUT_MS = 15_000L
        const val DEFAULT_READ_TIMEOUT_MS = 120_000L
        const val DEFAULT_WRITE_TIMEOUT_MS = 30_000L
        const val BEST_EFFORT_CANCEL_TIMEOUT_MS = 3_000L
        const val MAX_RESPONSE_BYTES = 512 * 1024

        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun defaultClient(
            connectTimeoutMs: Long,
            readTimeoutMs: Long,
            writeTimeoutMs: Long,
        ): OkHttpClient {
            return OkHttpClient.Builder()
                .connectTimeout(connectTimeoutMs, TimeUnit.MILLISECONDS)
                .readTimeout(readTimeoutMs, TimeUnit.MILLISECONDS)
                .writeTimeout(writeTimeoutMs, TimeUnit.MILLISECONDS)
                .callTimeout(readTimeoutMs + connectTimeoutMs, TimeUnit.MILLISECONDS)
                .followRedirects(false)
                .followSslRedirects(false)
                .build()
        }

        fun isHermesTool(name: String): Boolean {
            return name == TOOL_ASK_HERMES || name == TOOL_STEER_HERMES || name == TOOL_CANCEL_HERMES
        }

        fun errorResponse(message: String): JSONObject {
            return JSONObject()
                .put("status", "error")
                .put("error", message)
        }

        fun parseToolArgs(argsJson: String): JSONObject? {
            val raw = argsJson.ifBlank { "{}" }
            return runCatching { JSONObject(raw) }.getOrNull()
        }

        fun parseBridgeResponse(rawBody: String, httpCode: Int, successful: Boolean): JSONObject {
            val trimmed = rawBody.trim()
            if (trimmed.isEmpty()) {
                return if (successful) {
                    errorResponse("Hermes Bridge returned an empty response.")
                } else {
                    errorResponse("Hermes Bridge HTTP $httpCode")
                }
            }

            val parsed = runCatching { JSONObject(trimmed) }.getOrNull()
            if (parsed == null) {
                return if (successful) {
                    errorResponse("Hermes Bridge returned malformed JSON.")
                } else {
                    errorResponse("Hermes Bridge HTTP $httpCode")
                }
            }

            if (!successful) {
                parsed.put("status", "error")
                if (!parsed.has("error")) {
                    parsed.put("error", "Hermes Bridge HTTP $httpCode")
                }
            }
            return parsed
        }

        fun readBodyCapped(body: ResponseBody?): String? {
            if (body == null) return ""
            val source = body.source()
            source.request(MAX_RESPONSE_BYTES + 1L)
            if (source.buffer.size > MAX_RESPONSE_BYTES) {
                return null
            }
            return source.readUtf8()
        }
    }
}
