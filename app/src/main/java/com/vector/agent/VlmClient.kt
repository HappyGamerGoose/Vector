package com.vector.agent

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.util.Base64
import kotlin.concurrent.thread

/**
 * @param retryable worth sending again at once.
 * @param waitMs how long the server wants to be left alone before the next try.
 * @param temporary may well be over in a while, so a task in progress needn't end.
 * @param tooLong the model can't read this much.
 */
class ApiException(
    message: String,
    val retryable: Boolean = false,
    val waitMs: Long = 0,
    val temporary: Boolean = retryable,
    val tooLong: Boolean = false,
) : Exception(message)

/** How long a task that is under way waits when the model can't be reached. Nobody may be there to help, for example at night. */
object Patience {
    private const val OFTEN = 9
    private const val SELDOM = 24
    private const val SHORT_MS = 30_000L
    private const val LONG_MS = 300_000L

    /** What to wait after so many [failures] in a row, or null when it is time to ask the owner, after about two hours. */
    fun waitAfter(failures: Int): Long? = when {
        failures < OFTEN -> SHORT_MS
        failures < OFTEN + SELDOM -> LONG_MS
        else -> null
    }
}

/** Sends one prompt and one image to an OpenAI-compatible or Anthropic endpoint and returns the text reply. */
class VlmClient(private val config: Config, private val answerMs: Long = ANSWER_MINUTES * 60_000L) {
    @Volatile private var active: HttpURLConnection? = null
    @Volatile private var cancelled = false

    /** Aborts the request in flight. Closing a TLS socket does network I/O, so it can't run on the main thread. */
    fun cancel() {
        cancelled = true
        active?.let { thread { it.disconnect() } }
    }

    @Throws(ApiException::class, InterruptedException::class)
    fun complete(system: String, prompt: String, jpeg: ByteArray?): String {
        val image = jpeg?.let { Base64.getEncoder().encodeToString(it) }
        val body = when (config.endpoint.format) {
            ApiFormat.OPENAI -> openAiBody(system, prompt, image)
            ApiFormat.ANTHROPIC -> anthropicBody(system, prompt, image)
        }.toString().toByteArray()

        var delay = 2_000L
        repeat(RETRIES) {
            val wait = try {
                return send(body)
            } catch (e: ApiException) {
                if (!e.retryable || cancelled) throw e
                maxOf(delay, e.waitMs)
            }
            Thread.sleep(wait)
            delay *= 3
        }
        return send(body)
    }

    private fun openAiBody(system: String, prompt: String, image: String?): JSONObject {
        val content = JSONArray().put(JSONObject().put("type", "text").put("text", prompt))
        if (image != null) {
            val url = JSONObject().put("url", "data:image/jpeg;base64,$image")
            content.put(JSONObject().put("type", "image_url").put("image_url", url))
        }
        // No temperature or token limit: which of those a model accepts differs between providers.
        return JSONObject()
            .put("model", config.model)
            .put("stream", false)
            .put(
                "messages",
                JSONArray()
                    .put(JSONObject().put("role", "system").put("content", system))
                    .put(JSONObject().put("role", "user").put("content", content)),
            )
    }

    private fun anthropicBody(system: String, prompt: String, image: String?): JSONObject {
        val content = JSONArray()
        if (image != null) {
            val source = JSONObject().put("type", "base64").put("media_type", "image/jpeg").put("data", image)
            content.put(JSONObject().put("type", "image").put("source", source))
        }
        content.put(JSONObject().put("type", "text").put("text", prompt))
        return JSONObject()
            .put("model", config.model)
            .put("max_tokens", 16_000)
            .put("system", system)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", content)))
    }

    private fun send(body: ByteArray): String {
        if (cancelled) throw InterruptedException()
        val host = config.endpoint.host
        val url = URL(config.endpoint.url)
        if (url.protocol != "https" && !isOnLocalNetwork(url.host)) {
            throw ApiException("$host isn’t on your own network, so it needs an https address.")
        }
        val connection = url.openConnection() as HttpURLConnection
        active = connection
        var sent = false
        try {
            if (cancelled) throw InterruptedException() // cancel() may have come just before it could see this connection.
            connection.requestMethod = "POST"
            connection.connectTimeout = 20_000
            connection.readTimeout = answerMs.toInt()
            // Steps are far enough apart for servers to drop an idle connection, and a request on a dropped one fails.
            connection.setRequestProperty("Connection", "close")
            connection.instanceFollowRedirects = false // Never forward the key to another address.
            connection.doOutput = true
            connection.setFixedLengthStreamingMode(body.size)
            connection.setRequestProperty("Content-Type", "application/json")
            authorize(connection)
            connection.outputStream.use { it.write(body) }
            sent = true
            val started = System.nanoTime()

            val status = connection.responseCode
            val stream = if (status < 400) connection.inputStream else connection.errorStream
            val text = stream?.use { readAll(it, until = started + 2 * answerMs * 1_000_000) }.orEmpty()
            if (status in 300..399) {
                val other = connection.getHeaderField("Location")
                throw ApiException(if (other == null) "$host redirected to another address. Check the API URL." else "$host redirected to $other. Use that address as the API URL.")
            }
            if (status >= 400) throw httpError(status, text, connection.getHeaderField("Retry-After"))
            return when (config.endpoint.format) {
                ApiFormat.OPENAI -> readOpenAi(text)
                ApiFormat.ANTHROPIC -> readAnthropic(text)
            }
        } catch (e: IllegalArgumentException) {
            // Its message can contain the key, so don't repeat it.
            throw ApiException("Android can’t use this API URL or key. Check both in Settings.")
        } catch (e: IOException) {
            if (sent && e is SocketTimeoutException) throw ApiException("$host didn’t answer within $ANSWER_MINUTES minutes.", temporary = true)
            if (e is UnknownHostException) throw ApiException("Couldn’t find $host. Is the phone offline?", retryable = true)
            throw ApiException("Couldn’t reach $host: ${e.message ?: e.javaClass.simpleName}", retryable = true)
        } finally {
            connection.disconnect()
            active = null
        }
    }

    /** The read timeout starts over with every byte, and some servers go on sending blank lines while they wait for the model. */
    private fun readAll(stream: InputStream, until: Long): String {
        val text = ByteArrayOutputStream()
        val part = ByteArray(16_384)
        while (true) {
            val size = stream.read(part)
            if (size == -1) return text.toString("UTF-8")
            if (System.nanoTime() > until) throw ApiException("${config.endpoint.host} didn’t finish its answer within ${2 * ANSWER_MINUTES} minutes.", temporary = true)
            text.write(part, 0, size)
        }
    }

    /** Checks where the name really leads: a short name such as "server" can still point to the internet. */
    private fun isOnLocalNetwork(host: String): Boolean = try {
        InetAddress.getAllByName(host.trim('[', ']')).all { Endpoint.isPrivateHost(it.hostAddress.orEmpty()) }
    } catch (_: IOException) {
        throw ApiException("Couldn’t find $host. Is the phone offline?", retryable = true)
    }

    private fun authorize(connection: HttpURLConnection) {
        val key = config.apiKey
        if (config.endpoint.format == ApiFormat.ANTHROPIC) {
            connection.setRequestProperty("anthropic-version", "2026-10-21")
            if (key.isNotEmpty()) connection.setRequestProperty("x-api-key", key)
        } else if (key.isNotEmpty()) {
            connection.setRequestProperty("Authorization", "Bearer $key")
            if (config.endpoint.host.endsWith(".azure.com")) connection.setRequestProperty("api-key", key)
        }
    }

    private fun httpError(status: Int, body: String, retryAfter: String?): ApiException {
        val detail = errorMessage(body) ?: body.trim().take(300)
        val meaning = when (status) {
            401, 403 -> "The API key was rejected"
            404 -> "The address or model name wasn’t found"
            413 -> "The screenshot was too large for this server"
            429 -> "The API is limiting requests"
            in 500..599 -> "The API had a server error"
            else -> "The API refused the request"
        }
        return ApiException(
            "$meaning (HTTP $status)." + if (detail.isEmpty()) "" else " $detail",
            // An account that has run out of credit also gets a 429, and waiting won't help it.
            retryable = status == 408 || (status == 429 && "insufficient_quota" !in body) || status >= 500,
            waitMs = if (status == 429) limitWait(retryAfter) else 0,
            tooLong = status in setOf(400, 413, 422) && isTooLong(body),
        )
    }

    /** Most limits are per minute, so without other advice the retries are spread over about that long. */
    private fun limitWait(retryAfter: String?): Long =
        ((retryAfter?.trim()?.toDoubleOrNull() ?: 20.0) * 1000).toLong().coerceIn(1_000, 60_000)

    private fun readOpenAi(text: String): String = read(text) { json ->
        val choice = json.getJSONArray("choices").getJSONObject(0)
        val message = choice.getJSONObject("message")
        val content = when (val value = message.opt("content")) {
            is String -> value
            is JSONArray -> joinText(value)
            else -> ""
        }
        if (content.isBlank()) {
            val refusal = if (message.isNull("refusal")) "" else message.optString("refusal")
            throw ApiException(
                when {
                    refusal.isNotEmpty() -> "The model declined: $refusal"
                    choice.optString("finish_reason") == "length" -> "The model ran out of output tokens before answering."
                    else -> "The model sent an empty reply."
                },
                retryable = refusal.isEmpty() && choice.optString("finish_reason") != "length",
                temporary = refusal.isEmpty(),
            )
        }
        content
    }

    private fun readAnthropic(text: String): String = read(text) { json ->
        if (json.optString("stop_reason") == "refusal") throw ApiException("The model declined this request.")
        joinText(json.getJSONArray("content")).ifBlank {
            val ranOut = json.optString("stop_reason") == "max_tokens"
            throw ApiException(
                if (ranOut) "The model ran out of output tokens before answering." else "The model sent an empty reply.",
                retryable = !ranOut,
                temporary = true,
            )
        }
    }

    private fun read(text: String, answer: (JSONObject) -> String): String = try {
        answer(readJson(text) ?: throw JSONException("Not a JSON object"))
    } catch (_: JSONException) {
        reportedError(text)?.let { throw it }
        // In the middle of a task it is more likely that the server has a problem than that the address is wrong.
        throw ApiException("${config.endpoint.host} sent a reply this app can’t read. Check the API URL. It began: ${text.trim().take(120)}", temporary = true)
    }

    private fun joinText(parts: JSONArray): String = buildString {
        for (i in 0 until parts.length()) {
            val part = parts.optJSONObject(i) ?: continue
            if (part.optString("type") == "text") append(part.optString("text"))
        }
    }

    companion object {
        private const val RETRIES = 3
        private const val ANSWER_MINUTES = 5

        /** Every provider words it differently. */
        private val TOO_LONG = Regex(
            "context.{0,20}(length|window|size|limit)|(prompt|input|request) is too long|too many (input |prompt )?tokens|" +
                "(maximum|exceed).{0,40}\\btokens",
            RegexOption.IGNORE_CASE,
        )

        internal fun isTooLong(error: String) = TOO_LONG.containsMatchIn(error)

        /** Some gateways report errors with HTTP 200, and put the real status, if any, in the reply. Null if [body] has no error in it. */
        internal fun reportedError(body: String): ApiException? {
            val message = errorMessage(body) ?: return null
            val status = readError(body)?.optJSONObject("error")?.optInt("code") ?: 0
            val isFinal = "insufficient_quota" in body || (status in 400..499 && status != 408 && status != 429)
            return ApiException(
                "The API reported an error. $message",
                retryable = !isFinal && status >= 400,
                temporary = !isFinal,
                tooLong = isTooLong(body),
            )
        }

        internal fun errorMessage(body: String): String? {
            val json = readError(body) ?: return null
            // Android reads a null as the word "null".
            fun JSONObject.words(key: String) = if (isNull(key)) "" else optString(key)
            val message = json.optJSONObject("error")?.words("message") ?: json.words("error").ifEmpty { json.words("message") }
            return message.trim().take(300).ifEmpty { null }
        }

        /** Google puts its errors in a list. */
        private fun readError(body: String) = readJson(body) ?: readJson(body.trim().removeSurrounding("[", "]"))
    }
}
