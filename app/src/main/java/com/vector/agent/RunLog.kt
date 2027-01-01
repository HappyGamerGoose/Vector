package com.vector.agent

import android.os.Handler
import android.os.Looper
import java.util.concurrent.CopyOnWriteArrayList

/** The current or most recent run, kept in memory only, for the main screen to show. */
object RunLog {
    enum class State { NONE, RUNNING, DONE, FAILED, STOPPED }

    /** @param kind the name of the action, such as "tap". */
    class Entry(val action: String, val thought: String, val result: String, val kind: String = "")

    @Volatile var task = ""
        private set
    @Volatile var state = State.NONE
        private set
    @Volatile var summary = ""
        private set

    /** The latest ones. A task can go on for days. */
    val entries = CopyOnWriteArrayList<Entry>()

    /** How many earlier ones are no longer in [entries]. */
    @Volatile var dropped = 0
        private set

    /** Called on the main thread whenever anything above changes. */
    var onChange: (() -> Unit)? = null

    private const val MAX_ENTRIES = 1_000
    private val main = Handler(Looper.getMainLooper())

    fun start(task: String) {
        entries.clear()
        dropped = 0
        this.task = task
        summary = ""
        state = State.RUNNING
        notifyChange()
    }

    fun add(entry: Entry) {
        if (entries.size >= MAX_ENTRIES) {
            entries.removeAt(0)
            dropped++
        }
        entries += entry
        notifyChange()
    }

    fun finish(state: State, summary: String) {
        this.summary = summary
        this.state = state
        notifyChange()
    }

    /** Also for changes outside the run that the main screen shows, such as screen control being switched on. */
    fun notifyChange() {
        main.post { onChange?.invoke() }
    }
}
