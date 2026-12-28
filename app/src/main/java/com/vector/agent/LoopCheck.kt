package com.vector.agent

/**
 * Notices when a task goes round in circles: the same step on the same screen, again and again. There is no limit on how
 * long a task may be, so this is what keeps one that is stuck from running, and costing money, for ever.
 *
 * Filling in the same form for one receipt after the other also comes back to the same steps on the same screens. What tells
 * the two apart is that something new is typed or opened each time round.
 *
 * @param same whether two screens look alike.
 */
class LoopCheck<S>(private val same: (S, S) -> Boolean) {
    private class Step<S>(val screen: S, val action: String, val isNew: Boolean)

    /**
     * How often a step has been taken on the same screen lately, this time included.
     *
     * @param inVain the same for the last few steps only, and without the times that came after something new.
     */
    class Count(val times: Int, val inVain: Int) {
        val isWorthAWarning get() = inVain >= WARNING

        /** Even something new each time, such as other words to search for, leads nowhere after so many times. */
        val isStuck get() = inVain >= STUCK || times >= STUCK_ANYWAY
    }

    private val steps = ArrayDeque<Step<S>>()
    private var waited = false

    /** Records a step. @param brings that it types or opens something, which counts as new the first time. */
    fun count(screen: S, action: String, isWait: Boolean = false, brings: Boolean = false): Count {
        // Waiting, or looking again after a wait, is how to watch for something. That isn't being stuck.
        val watching = isWait || waited
        waited = isWait
        if (watching) return Count(1, 1)
        steps.addLast(Step(screen, action, isNew = brings && steps.none { it.action == action }))
        if (steps.size > REMEMBERED) steps.removeFirst()

        var times = 0
        var inVain = 1
        var somethingNew = true
        steps.forEachIndexed { i, step ->
            val isLate = steps.size - i <= LATELY
            if (step.isNew || steps.size - i == LATELY) somethingNew = true
            if (step.action != action || !same(step.screen, screen)) return@forEachIndexed
            times++
            // A long task comes back to the same places now and then, such as the home screen. That isn't being stuck.
            if (!somethingNew && isLate) inVain++
            somethingNew = false
        }
        return Count(times, inVain)
    }

    fun clear() = steps.clear()

    private companion object {
        const val REMEMBERED = 400
        const val LATELY = 60
        const val WARNING = 4
        const val STUCK = 10
        const val STUCK_ANYWAY = 100
    }
}
