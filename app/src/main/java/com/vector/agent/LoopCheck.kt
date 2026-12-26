package com.vector.agent

/**
 * Notices when a task goes round in circles: the same step on the same screen, again and again. There is no limit on how
 * long a task may be, so this is what keeps one that is stuck from running, and costing money, for ever.
 *
 * @param same whether two screens look alike.
 */
class LoopCheck<S>(private val same: (S, S) -> Boolean) {
    private class Step<S>(val screen: S, val action: String)

    private val steps = ArrayDeque<Step<S>>()
    private var waited = false

    /** Records a step and returns how often it has been taken on this screen lately, this time included. */
    fun count(screen: S, action: String, isWait: Boolean = false): Int {
        // Waiting, or looking again after a wait, is how to watch for something. That isn't being stuck.
        val watching = isWait || waited
        waited = isWait
        if (watching) return 1
        steps.addLast(Step(screen, action))
        if (steps.size > REMEMBERED) steps.removeFirst()
        return steps.count { it.action == action && same(it.screen, screen) }
    }

    fun clear() = steps.clear()

    private companion object {
        const val REMEMBERED = 60
    }
}
