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
