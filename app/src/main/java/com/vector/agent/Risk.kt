package com.vector.agent

import android.view.inputmethod.EditorInfo
import java.net.IDN
import java.net.URI
import java.net.URISyntaxException

/**
 * The app's own rules about which steps involve the owner, so that this doesn't rest on the model alone.
 * Button names are matched in English only; for other languages the model's own "risky" flag is what counts.
 */
object Risk {
    private const val RISKY = "send|pay|buy|purchase|place (an? |my |your )?(order|bid)|order now|reorder|check ?out|" +
        "(proceed|continue|go) to pay(ment)?|make (a )?payment|subscribe|renew|upgrade|top ?up|recharge|donate|transfer|withdraw|" +
        "sell|bid|delete|erase|remove|clear (all|data|storage|history|cache)|discard|deactivate|disable|turn off|" +
        "publish|post|repost|tweet|retweet|reply|confirm|submit|approve|accept|agree|sign up|register|join|" +
        "share (now|location|my|your|with)|block|unblock|unfriend|unfollow|reset|call|book|reserve|sign out|log out|" +
        "cancel \\w+"

    /** These change what apps, including this one, are able to do, so the owner is asked even with approvals off. */
    private const val SECURITY = "allow|permit|grant|authori[sz]e|while using the app|only this time|install|uninstall|play protect|" +
        "unknown apps|restricted settings|developer options|(usb|wireless) debugging|device admin|screen lock|factory reset|" +
        "erase all data|vpn|usage access|notification access|over other apps|modify system settings|" +
        "start now|start recording|share (your |the )?(entire )?screen|share one app"

    private val RISKY_WORDS = Regex("\\b($RISKY)\\b", RegexOption.IGNORE_CASE)
    private val SECURITY_WORDS = Regex("\\b($SECURITY)\\b", RegexOption.IGNORE_CASE)
    private val REFUSAL = Regex("^((don.?t|do not|deny|not now)\\b.*|cancel)$", RegexOption.IGNORE_CASE)
    private val COOKIES = Regex("^(accept|allow|reject)( all| necessary| optional)*( cookies)$|^accept all$", RegexOption.IGNORE_CASE)

    /** Spending money, where the amount matters as much as the button. */
    private val SPENDING = Regex(
        "\\b(pay|payment|buy|purchase|order|bid|check ?out|subscribe|renew|upgrade|top ?up|recharge|donate|transfer|send|confirm|book)\\b",
        RegexOption.IGNORE_CASE,
    )

    /** Longer names are list rows and message previews, where these words are just content, unless it is a real button. */
    private const val LONGEST_NAME = 40

    fun looksRisky(label: String, isButton: Boolean = false): Boolean =
        mentions(RISKY_WORDS, label, isButton) || changesSecurity(label, isButton)

    fun changesSecurity(label: String, isButton: Boolean = false): Boolean = mentions(SECURITY_WORDS, label, isButton)

    /** Anything but the start of a long row is taken to be content. Its start still counts: "Confirm payment of ... to ...". */
    private fun mentions(words: Regex, label: String, isButton: Boolean): Boolean {
        if (REFUSAL.matches(label) || COOKIES.matches(label)) return false
        if (isButton || label.length <= LONGEST_NAME) return words.containsMatchIn(label)
        val title = label.substringBefore(" | ")
        return if (title.length <= LONGEST_NAME) words.containsMatchIn(title) else words.matchesAt(title, 0)
    }

    /** Ignores digits and punctuation, which keep changing in things like timers and unread counts, unless there is nothing else. */
    fun sameLabel(a: String, b: String): Boolean {
        val letters = a.filter(Char::isLetter)
        return if (letters.isEmpty()) a == b else letters == b.filter(Char::isLetter)
    }

    /** True if the owner's yes to pressing [approved] also covers [now]. For payments the amount has to be the same too. */
    fun isStillApproved(approved: String, now: String): Boolean =
        if (SPENDING.containsMatchIn(approved)) approved == now else sameLabel(approved, now)

    fun isSpending(label: String): Boolean = SPENDING.containsMatchIn(label)

    private const val CURRENCY = "(\\p{Sc}|\\b(rs|inr|usd|eur|gbp|aud|cad|aed|sgd|chf|jpy)\\b)"
    private val MONEY = Regex(CURRENCY, RegexOption.IGNORE_CASE)

    fun mentionsMoney(text: String): Boolean = MONEY.containsMatchIn(text)

    /** Without a currency, times, countdowns and the like don't count, because they are always changing. */
    private val NUMBER = Regex(
        "$CURRENCY\\.? ?\\d[\\d.,]*|(?<![\\d:.,])\\d[\\d.,]*+(?!:\\d)" +
            "(?! ?(s|secs?|seconds?|m|mins?|minutes?|h|hrs?|hours?|days?|left|people|viewers?|viewing|views|others)\\b)( ?$CURRENCY)?",
        RegexOption.IGNORE_CASE,
    )

    /**
     * The numbers in [text] that may be an amount of money. A currency isn't needed for that: some apps show it apart from
     * the number, or leave it out.
     */
    fun amounts(text: String): List<String> = NUMBER.findAll(text).map { it.value.trimEnd('.', ',') }.toList()

    private val OWNER_ONLY = Regex(
        "(^|\\.)(permissioncontroller|packageinstaller|vpndialogs|credentialmanager)$|^com\\.lbe\\.security\\.miui$",
    )

    /** Screens where Android asks the owner to grant trust. No app should answer those, so the agent never touches them. */
    fun isOwnerOnly(packageName: String): Boolean = OWNER_ONLY.containsMatchIn(packageName)

    // --- Web addresses ---

    private val SEARCH_ENGINES = setOf("google.com", "bing.com", "duckduckgo.com")

    /** Not the parts of an email address, and not file names such as notes.zip, although those endings exist for sites too. */
    private val NAMED_SITE = Regex("(?<![@\\w.-])[a-z0-9-]+(\\.[a-z0-9-]+)*\\.(?!(zip|mov|md|py|sh|pl|rs|ps)\\b)[a-z0-9-]+(?![\\w.-]*@)")

    /**
     * True for a site the owner didn't name. Something on screen could trick the model into opening an address
     * that carries what it has seen to a stranger.
     */
    fun isUnexpectedSite(url: String, task: String): Boolean {
        val uri = parse(url) ?: return true
        val host = uri.host?.lowercase()?.removePrefix("www.") ?: return true
        if (host in SEARCH_ENGINES && uri.path.orEmpty() in setOf("", "/", "/search")) return false
        return NAMED_SITE.findAll(task.lowercase())
            .map { it.value.removePrefix("www.") }
            .none { host == it || host.endsWith(".$it") }
    }

    private fun parse(url: String): URI? = try {
        URI(url.trim())
    } catch (_: URISyntaxException) {
        null
    }

    /** Where an address leads. Of a long name only the end is kept, because that is the part that says whose site it is. */
    fun siteName(url: String): String {
        val name = parse(url)?.host ?: url.substringAfter("://").substringBefore('/')
        val host = try {
            IDN.toASCII(name) // Foreign letters can look just like the ones in a well-known name.
        } catch (_: IllegalArgumentException) {
            name
        }
        if (host.length <= LONGEST_SITE) return host
        // Starts at a whole part of the name, unless the last two don't even fit.
        val parts = host.takeLast(LONGEST_SITE + 1).substringAfter('.')
        return "…" + if ('.' in parts) parts else host.takeLast(LONGEST_SITE)
    }

    private const val LONGEST_SITE = 26
    private val SCHEME = Regex("^(([a-z][a-z0-9+.-]*)://|(javascript|data|file|intent|content|about|view-source|blob):)", RegexOption.IGNORE_CASE)

    /** Browsers don't mind how many slashes follow, or none. */
    private val WEB_SCHEME = Regex("^(https?):[/\\\\]*", RegexOption.IGNORE_CASE)

    /** Characters that browsers read as a dot in a site's name. */
    private val DOTS = Regex("[\u3002\uFF0E\uFF61]")

    /** The address that a browser would open for [text] typed in its address bar, or null if it would search for it. */
    fun typedAddress(text: String): String? {
        val typed = text.filterNot { it in "\r\n\t" }.trim().replace(DOTS, ".").replace(WEB_SCHEME) { it.groupValues[1] + "://" }
        val scheme = SCHEME.find(typed)?.value.orEmpty()
        val rest = typed.removePrefix(scheme)
        val host = rest.takeWhile { it !in "/?#" }.trim()
        if (scheme.isEmpty() && (host.isEmpty() || host.any(Char::isWhitespace))) return null
        val isAddress = scheme.isNotEmpty() || host.any { it in ".:%@\\" } || rest.startsWith("$host/")
        return if (!isAddress) null else if (scheme.isEmpty()) "https://$rest" else typed
    }

    // --- Typing ---

    /** Payment card numbers have 13 to 19 digits, perhaps in groups of three or more, and pass the Luhn checksum. */
    fun hasCardNumber(text: String): Boolean {
        val groups = Regex("\\d{3,}").findAll(text).toList()
        for (first in groups.indices) {
            var digits = ""
            for (i in first until groups.size) {
                if (i > first && !isGap(text.substring(groups[i - 1].range.last + 1, groups[i].range.first))) break
                digits += groups[i].value
                if (digits.length > 19) break
                if (digits.length >= 13 && passesLuhn(digits)) return true
            }
        }
        return false
    }

    private fun isGap(between: String) = between.length <= 3 && between.all { it.isWhitespace() || it in ".-\u2013\u00B7" }

    private fun passesLuhn(digits: String): Boolean {
        if (digits.all { it == '0' }) return false
        val sum = digits.reversed().mapIndexed { i, c ->
            val digit = c.digitToInt()
            if (i % 2 == 0) digit else (digit * 2).let { if (it > 9) it - 9 else it }
        }.sum()
        return sum % 10 == 0
    }

    private val SEARCH = Regex("\\b(search|find)\\b", RegexOption.IGNORE_CASE)

    fun isSearchField(name: String): Boolean = SEARCH.containsMatchIn(name)

    /**
     * False only when the keyboard's enter key seems to do something harmless: search, go to the next field or start a
     * new line. Many web pages send on enter without saying so.
     *
     * @param options the field's imeOptions, or null when Android doesn't tell.
     */
    fun enterMaySend(options: Int?, onWebPage: Boolean, fieldName: String): Boolean = when {
        options == null -> !isSearchField(fieldName)
        options and EditorInfo.IME_MASK_ACTION in HARMLESS_ENTER -> false
        options and EditorInfo.IME_MASK_ACTION == EditorInfo.IME_ACTION_SEND -> true
        else -> (onWebPage || options and EditorInfo.IME_FLAG_NO_ENTER_ACTION == 0) && !isSearchField(fieldName)
    }

    private val HARMLESS_ENTER = setOf(
        EditorInfo.IME_ACTION_SEARCH, EditorInfo.IME_ACTION_NEXT, EditorInfo.IME_ACTION_PREVIOUS, EditorInfo.IME_ACTION_DONE,
    )
}
