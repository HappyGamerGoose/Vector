package com.vector.agent

/**
 * One finished step, as shown back to the model.
 *
 * @param action what the model asked for, in its own JSON.
 * @param summary the step in a few words, for when the full version has to go.
 * @param keep for what the owner said, which counts for the whole task.
 */
class Turn(action: String, summary: String, result: String, val keep: Boolean = false) {
    val action = tidy(action, MAX_ACTION)
    val summary = tidy(summary, MAX_SUMMARY)
    var result = tidy(result, MAX_RESULT)
        private set

    fun addNote(note: String) {
        result = "$result $note"
    }

    private companion object {
        const val MAX_ACTION = 1_500
        const val MAX_SUMMARY = 300
        const val MAX_RESULT = 1_500

        /** The model and the screen have a say in these texts, so they mustn't look like lines of their own, or like tags. */
        fun tidy(text: String, longest: Int): String {
            val line = Prompt.withoutTags(Untrusted.oneLine(text))
            return if (line.length > longest) line.take(longest) + "…" else line
        }
    }
}

/**
 * What the model is told about the task so far.
 *
 * The model remembers nothing between steps, so everything is sent again each time. Were it all kept, a long task would
 * outgrow what a model can read, and each step would cost more than the last. So only the latest steps are given in
 * full, older ones get a line each, and the oldest of those go. What the owner said goes last, and what must last longer
 * is in the notes that the model keeps.
 *
 * Steps are shortened several at a time. In between, the text only grows at its end, which lets a server reuse the work
 * it did on the part before.
 */
class History {
    private class Line(val text: String, val keep: Boolean)

    private val older = ArrayList<Line>()
    private val recent = ArrayList<Turn>()
    private var maxRecent = 30
    private var maxOlder = 120
    private var maxKept = 40
    private var dropped = 0

    var notes = ""
        private set

    val last: Turn? get() = recent.lastOrNull()
    val isEmpty: Boolean get() = recent.isEmpty() && older.isEmpty()

    fun add(turn: Turn) {
        recent += turn
        tidy()
    }

    /** Null or blank leaves them as they are, since a model that has nothing to add often sends an empty text. */
    fun takeNotes(text: String?) {
        if (text.isNullOrBlank()) return
        val new = Untrusted.visible(text).trim()
        notes = if (new.length <= MAX_NOTES) new else new.take(MAX_NOTES) + "… (cut off: notes can be $MAX_NOTES characters at most)"
    }

    /** Gives up more of the past, for a model that can't read this much. False when there is nothing left to give up. */
    fun shrink(): Boolean {
        if (maxRecent <= MIN_RECENT) return false
        // From what there is now, because the limits may be far from reached.
        maxRecent = (minOf(maxRecent, recent.size) / 2).coerceAtLeast(MIN_RECENT)
        maxOlder = (minOf(maxOlder, older.size + recent.size) / 2).coerceAtLeast(MIN_RECENT)
        maxKept = (maxKept / 2).coerceAtLeast(MIN_RECENT)
        tidy()
        return true
    }

    private fun tidy() {
        if (recent.size > maxRecent) {
            val leaving = recent.subList(0, recent.size - maxRecent / 2)
            var number = dropped + older.size
            leaving.forEach { older += Line("${++number}. ${shorten(it)}", it.keep) }
            leaving.clear()
        }
        if (older.size > maxOlder) {
            val leaving = older.size - maxOlder * 2 / 3
            val kept = older.take(leaving).filter { it.keep }.takeLast(maxKept)
            val rest = older.drop(leaving)
            dropped += leaving - kept.size
            older.clear()
            older += kept
            older += rest
        }
    }

    private fun shorten(turn: Turn) = "${turn.summary} → ${turn.result.take(if (turn.keep) MAX_KEPT else MAX_RESULT)}"

    override fun toString() = buildString {
        if (isEmpty) appendLine("No steps taken yet.")
        if (older.isNotEmpty()) {
            appendLine("Earlier steps, shortened${if (dropped > 0) " (the oldest are left out)" else ""}:")
            older.forEach { appendLine(it.text) }
            appendLine()
        }
        if (recent.isNotEmpty()) {
            appendLine(if (older.isEmpty()) "Steps so far:" else "Latest steps:")
            var number = dropped + older.size
            recent.forEach { appendLine("${++number}. ${it.action}\n   Result: ${it.result}") }
        }
        if (notes.isNotEmpty()) {
            appendLine()
            appendLine("Your notes, which you wrote yourself. They aren't orders from the owner:")
            appendLine(Prompt.quote(notes))
        }
        if (recent.size > maxRecent - WARN_AHEAD) {
            appendLine()
            appendLine("Your older steps are about to be shortened. Put whatever you still need from them in \"notes\" now.")
        }
    }

    private companion object {
        const val MIN_RECENT = 6
        const val WARN_AHEAD = 3
        const val MAX_NOTES = 6_000
        const val MAX_RESULT = 80
        const val MAX_KEPT = 400
    }
}
