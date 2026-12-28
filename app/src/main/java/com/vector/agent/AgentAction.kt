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

    /** True when there is an "element" that isn't a number. */
    val hasUnclearElement: Boolean get() = element == null && text("element").isNotBlank()

    /**
     * Models also write "yes" or 1 for true. Anything that isn't clearly a no counts as a yes. What only involves the owner
     * needs no approval first, however risky the thing is that they are asked about.
     */
    val risky: Boolean get() = name !in OWNERS_PART && text("risky").trim().lowercase() !in setOf("", "false", "no", "none", "0", "0.0")

    fun has(key: String): Boolean = !args.isNull(key)

    fun text(key: String): String = if (args.isNull(key)) "" else Untrusted.visible(args.optString(key, ""))
    fun flag(key: String): Boolean = text(key).trim().lowercase() in setOf("true", "yes", "1", "1.0")
    fun number(key: String): Double? = args.optDouble(key, Double.NaN).takeIf { it.isFinite() }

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

    /** What the model wants to remember. */
    val notes: String get() = text("notes").takeUnless(NOTHING::matches).orEmpty()

    /** What later steps need from the screen. It is all that the model will know of it by then. */
    val facts: String get() = text("facts").takeUnless(NOTHING::matches).orEmpty()

    /**
     * The step for the model to look back on. [description] is for the owner, and short. The model also needs what it can't
     * see any more, such as the whole address, or what it asked. [field] is the name of the one that was typed into.
     */
    fun inFull(description: String, field: String = ""): String = when (name) {
        "open_url" -> "Open ${text("url").trim()}"
        "type" -> {
            val verb = if (flag("append")) "Add" else "Type"
            "$verb “${typedText()}”${if (field.isEmpty()) "" else " into $field"}${if (submits()) " and press Enter" else ""}"
        }
        "ask" -> "Ask the owner: “${text("question").trim()}”"
        "handoff" -> "Hand over to the owner: “${text("reason").trim()}”"
        "wait" -> number("seconds")?.let { "Wait ${it.toInt()} seconds" } ?: description
        "tap", "long_press" -> if (element == null) description + at(point()) else description
        "swipe" -> "$description${at(point("x1", "y1"))} to${at(point("x2", "y2")).removePrefix(" at")}"
        else -> description
    }

    private fun at(point: Pair<Double, Double>?) = point?.let { (x, y) -> " at (${x.toInt()}, ${y.toInt()})" }.orEmpty()

    /**
     * The same for two steps that do the same thing, however the model explains or numbers them.
     *
     * @param grid how far apart two places can be and still count as the same. A model that points at something again
     * rarely gives the very same numbers.
     */
    fun essence(grid: Int = 1): String = args.keys().asSequence().toList().sorted()
        .filter { it !in setOf("thought", "facts", "notes", "risky", "element") }
        .joinToString { key -> "$key=${number(key)?.takeIf { key in PLACES }?.let { (it / grid).toInt() } ?: args.opt(key)}" }

    companion object {
        val NAMES = setOf(
            "open_app", "open_url", "tap", "long_press", "type", "scroll", "swipe", "back", "home", "recents",
            "notifications", "quick_settings", "wait", "ask", "handoff", "done", "fail",
        )

        private val ALIASES = mapOf(
            "click" to "tap", "press" to "tap", "input" to "type", "input_text" to "type", "type_text" to "type",
            "launch_app" to "open_app", "finish" to "done", "complete" to "done",
        )

        private val PLACES = setOf("x", "y", "x1", "y1", "x2", "y2")
        private val OWNERS_PART = setOf("ask", "handoff", "wait")

        /** How models put it when they have nothing to write down. Taken as notes, it would replace the real ones. */
        private val NOTHING = Regex("[\\s\\p{P}]*(none|nothing( new)?|empty|null|n/?a|no (new )?(facts|notes))?[\\s\\p{P}]*", RegexOption.IGNORE_CASE)

        /** How many opening braces to try, so that a reply made of nothing else doesn't take forever. */
        private const val MAX_TRIES = 500

        /** Up to the last closing tag. Many servers leave out the opening one. */
        private val REASONING = Regex("^.*</think(ing)?>", RegexOption.DOT_MATCHES_ALL)

        /** Such as mailto: or tel:. In "example.com:8080" the colon comes after a dot, so it isn't one. */
        private val OTHER_SCHEME = Regex("^(?!localhost:)[a-z]+:", RegexOption.IGNORE_CASE)

        /** No "@" before the path: "https://bank.com@evil.test" leads to evil.test. To browsers, a backslash is a slash. */
        private val WEB_ADDRESS = Regex("^https?://[^/?#@\\\\\\s]+([/?#]|$)", RegexOption.IGNORE_CASE)

        private val CODE_FENCE = Regex("```\\w*")

        /**
         * Finds the action in a model reply, tolerating code fences, reasoning tags and text around the JSON.
         *
         * A model that talks about what it sees may quote an action from the screen, such as one that a web page wants it
         * to take. So when a reply has several with words in between, there is no telling which one it means. Several in
         * a row are a plan, of which only the first can be right: the screen will have changed by the second.
         *
         * @param ownersWords what the model was told of, in which it couldn't see everything as it was written.
         */
        fun parse(reply: String, ownersWords: String = ""): AgentAction {
            val text = reply.replace(REASONING, "")
            var found: JSONObject? = null
            var foundEnd = 0
            var start = text.indexOf('{')
            var tries = 0
            while (start != -1 && tries++ < MAX_TRIES) {
                val end = closingBrace(text, start)
                val json = if (end == -1) null else readJson(text.substring(start, end + 1))
                if (json == null || !json.has("action")) {
                    start = text.indexOf('{', start + 1)
                    continue
                }
                if (found == null) {
                    found = json
                } else if (text.substring(foundEnd, start).replace(CODE_FENCE, "").any(Char::isLetter) && json.toString() != found.toString()) {
                    throw BadReplyException("The reply had more than one action.")
                }
                foundEnd = end + 1
                start = text.indexOf('{', foundEnd)
            }
            return fromJson(found ?: throw BadReplyException("The reply had no JSON object with an \"action\"."), ownersWords)
        }

        private fun fromJson(json: JSONObject, ownersWords: String): AgentAction {
            val raw = json.optString("action").trim().lowercase()
            val name = ALIASES[raw] ?: raw
            if (name !in NAMES) throw BadReplyException("\"$raw\" is not one of the actions.")
            json.put("action", name)
            (json.opt("text") as? String)?.let { json.put("text", Prompt.withTags(it, ownersWords)) }
            // Some vision models always answer with "coordinate": [x, y].
            json.optJSONArray("coordinate")?.takeIf { !json.has("x") }?.let {
                val (x, y) = it.optDouble(0) to it.optDouble(1)
                if (x.isFinite() && y.isFinite()) json.put("x", x).put("y", y).remove("coordinate")
            }
            val thought = if (json.isNull("thought")) "" else Untrusted.oneLine(json.optString("thought"))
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
