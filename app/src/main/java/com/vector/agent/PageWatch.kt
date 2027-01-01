package com.vector.agent

/**
 * Notices when a browser still describes the page that it has just left. Chrome 124 does that after "back": the picture
 * shows one page, and the list of what is on the screen comes from another. Whatever Vector checked against such a list
 * would be worth nothing.
 *
 * @param samePicture whether two pictures look alike.
 */
class PageWatch<P>(private val samePicture: (P?, P?) -> Boolean) {
    private class Page<P>(val parts: List<Any>, val address: String?, val picture: P?)

    private var last: Page<P>? = null
    private var outdated = false

    /**
     * Another address and another picture, but the very same description, can't be right.
     *
     * @param parts everything on the page. Empty if there is no page.
     * @param address what the address bar says, or null when it is out of sight.
     */
    fun isOutdated(parts: List<Any>, address: String?, picture: P?): Boolean {
        if (parts.isEmpty()) return false
        val before = last
        outdated = before != null && address != null && before.address != null && address != before.address &&
            parts == before.parts && !samePicture(before.picture, picture)
        if (!outdated) last = Page(parts, address ?: before?.address, picture)
        return outdated
    }

    /** For looking again at a screen that was checked before. */
    fun isStillOutdated(parts: List<Any>): Boolean = outdated && parts == last?.parts
}

/** Watches for [wanted] while a list goes by. What is in sight at the start doesn't count, unless it leaves and one like it comes up. */
class Lookout(private val wanted: String, labels: List<String>) {
    private var known = thoseIn(labels)
    val isInSight = known.isNotEmpty()

    fun comesUp(labels: List<String>): Boolean {
        val here = thoseIn(labels)
        return (here - known).isNotEmpty().also { known = here }
    }

    private fun thoseIn(labels: List<String>) = labels.filter { it.contains(wanted, ignoreCase = true) }.toSet()
}

/**
 * What a step brought up on a screen that otherwise stayed as it was, such as a total or an error message. In a long list
 * a model easily overlooks one new line. Empty if most of the screen is new, or so much of it that it is plain to see.
 */
internal fun appeared(before: List<String>, now: List<String>): List<String> {
    val old = before.filter { it.isNotEmpty() }.toSet()
    val new = now.filter { it.isNotEmpty() && it !in old }.distinct()
    val stayed = old.count(now.toSet()::contains)
    return if (new.size > MAX_NEW || stayed * 2 < old.size || stayed < 2) emptyList() else new
}

private const val MAX_NEW = 4

/**
 * What was pressed on which web page. A page that is opened again often shows nothing of it, and a model then tends to do
 * it all once more, which could book or send something twice.
 */
internal class PagePresses {
    private val pages = mutableMapOf<String, MutableList<String>>()

    fun add(page: String, name: String) {
        if (page.isNotEmpty() && name.isNotEmpty()) pages.getOrPut(plain(page), ::mutableListOf) += name
    }

    /** What to say when [url] is opened. Empty if nothing was pressed there. */
    fun reminder(url: String): String {
        val names = pages[plain(url)] ?: return ""
        // The advice comes first, because the end is cut off once the step is an old one.
        return " You have been here before, and what you pressed most likely counted, even if the page shows nothing of it. Don't do it again, or it may " +
            "happen twice: use \"done\" and say that there was no confirmation. Only if you never pressed the last button, such as Save or Book, " +
            "what you chose is gone. You pressed: ${names.takeLast(MAX_NAMES).joinToString()}."
    }

    private fun plain(url: String) = url.trim().substringAfter("://").substringBefore('#').removePrefix("www.").trimEnd('/').lowercase()

    private companion object {
        const val MAX_NAMES = 12
    }
}
