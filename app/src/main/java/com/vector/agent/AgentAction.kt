package com.vector.agent

import org.json.JSONException
import org.json.JSONObject

class BadReplyException(message: String) : Exception(message)

/** Null if it isn't a JSON object, or is nested so deeply that reading it runs out of stack. */
fun readJson(text: String): JSONObject? = try {
    JSONObject(text)
} catch (_: JSONException) {
    null
} catch (_: StackOverflowError) {
    null
}

/** One step chosen by the model. Arguments stay in [args] because each action uses only a few of them. */
class AgentAction private constructor(val name: String, val thought: String, private val args: JSONObject) {

    val element: Int? get() = number("element")?.toInt()

    /** Models also write "yes" or 1 for true. Anything that isn't clearly a no counts as a yes. */
    val risky: Boolean get() = text("risky").trim().lowercase() !in setOf("", "false", "no", "none", "0", "0.0")

    fun text(key: String): String = if (args.isNull(key)) "" else args.optString(key, "")
    fun flag(key: String): Boolean = args.optBoolean(key, false)
    fun number(key: String): Double? = args.optDouble(key, Double.NaN).takeUnless { it.isNaN() }

    fun point(xKey: String = "x", yKey: String = "y"): Pair<Double, Double>? {
        val x = number(xKey) ?: return null
        val y = number(yKey) ?: return null
        return x to y
    }

    /** Without a line break at the end, because that is a press of the enter key. */
    fun typedText(): String = text("text").trimEnd('\r', '\n')

    fun submits(): Boolean = flag("submit") || text("text").length > typedText().length

    /** The web address to open, or null if there isn't a usable one. Models often leave out the https. */
    fun webAddress(): String? {
        val raw = text("url").trim()
        val full = if ("://" in raw || OTHER_SCHEME.containsMatchIn(raw)) raw else "https://$raw"
        return if (WEB_ADDRESS.containsMatchIn(full)) full.substringBefore(':').lowercase() + ":" + full.substringAfter(':') else null
    }

    /** What the model wants to remember. Not part of [toJson], because it is shown back separately. */
    val notes: String get() = text("notes")

    fun toJson(): String = JSONObject(args.toString()).apply { remove("notes") }.toString()

    /** The same for two steps that do the same thing, however the model explains or numbers them. */
    fun essence(): String = args.keys().asSequence().toList().sorted()
        .filter { it !in setOf("thought", "notes", "risky", "element") }
        .joinToString { "$it=${args.opt(it)}" }

    companion object {
        val NAMES = setOf(
            "open_app", "open_url", "tap", "long_press", "type", "scroll", "swipe", "back", "home", "recents",
            "notifications", "quick_settings", "wait", "ask", "handoff", "done", "fail",
        )

        private val ALIASES = mapOf(
            "click" to "tap", "press" to "tap", "input" to "type", "input_text" to "type", "type_text" to "type",
            "launch_app" to "open_app", "finish" to "done", "complete" to "done",
        )

        /** How many opening braces to try, so that a reply made of nothing else doesn't take forever. */
        private const val MAX_TRIES = 500

        /** Up to the last closing tag. Many servers leave out the opening one. */
        private val REASONING = Regex("^.*</think(ing)?>", RegexOption.DOT_MATCHES_ALL)

        /** Such as mailto: or tel:. In "example.com:8080" the colon comes after a dot, so it isn't one. */
        private val OTHER_SCHEME = Regex("^(?!localhost:)[a-z]+:", RegexOption.IGNORE_CASE)

        /** No "@" before the path: "https://bank.com@evil.test" leads to evil.test. */
        private val WEB_ADDRESS = Regex("^https?://[^/?#@\\s]+([/?#]|$)", RegexOption.IGNORE_CASE)

        /** Finds the action in a model reply, tolerating code fences, reasoning tags and text around the JSON. */
        fun parse(reply: String): AgentAction {
            val text = reply.replace(REASONING, "")
            var start = text.indexOf('{')
            var tries = 0
            while (start != -1 && tries++ < MAX_TRIES) {
                val end = closingBrace(text, start)
                if (end != -1) {
                    val json = readJson(text.substring(start, end + 1))
                    if (json != null && json.has("action")) return fromJson(json)
                }
                start = text.indexOf('{', start + 1)
            }
            throw BadReplyException("The reply had no JSON object with an \"action\".")
        }

        private fun fromJson(json: JSONObject): AgentAction {
            val raw = json.optString("action").trim().lowercase()
            val name = ALIASES[raw] ?: raw
            if (name !in NAMES) throw BadReplyException("\"$raw\" is not one of the actions.")
            json.put("action", name)
            // Some vision models always answer with "coordinate": [x, y].
            json.optJSONArray("coordinate")?.takeIf { it.length() >= 2 && !json.has("x") }?.let {
                json.put("x", it.optDouble(0))
                json.put("y", it.optDouble(1))
                json.remove("coordinate")
            }
            val thought = if (json.isNull("thought")) "" else json.optString("thought").trim()
            return AgentAction(name, thought, json)
        }

        private fun closingBrace(text: String, start: Int): Int {
            var depth = 0
            var inString = false
            var i = start
            while (i < text.length) {
                val c = text[i]
                when {
                    inString && c == '\\' -> i++
                    c == '"' -> inString = !inString
                    inString -> Unit
                    c == '{' -> depth++
                    c == '}' -> if (--depth == 0) return i
                }
                i++
            }
            return -1
        }
    }
}
