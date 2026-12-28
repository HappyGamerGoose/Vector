package com.vector.agent

import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The card that floats over other apps while a task runs: progress, a Stop button, and questions. */
class Overlay(private val service: AgentService) {

    class Reply(val accepted: Boolean, val text: String)

    private val main = Handler(Looper.getMainLooper())
    private val windows = service.getSystemService(WindowManager::class.java)
    private val params = LayoutParams(
        LayoutParams.WRAP_CONTENT, // Set in place().
        LayoutParams.WRAP_CONTENT,
        LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCH_MODAL or LayoutParams.FLAG_KEEP_SCREEN_ON,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        title = "Vector"
        softInputMode = LayoutParams.SOFT_INPUT_STATE_VISIBLE
    }

    @Volatile private var card: OverlayCard? = null
    private var message by mutableStateOf(CardMessage("", ""))
    private var closed = false

    /** The last card of a run, until the owner has seen it. They may have been away when the task ended. */
    private var result: CardMessage? = null

    private val letSleep = Runnable { setFlag(LayoutParams.FLAG_KEEP_SCREEN_ON, false) }

    /** The phone can be locked without its screen going off, and nothing tells an app about that. */
    private val watchLock = object : Runnable {
        override fun run() {
            if (card == null) return
            if (service.isLocked()) service.phoneLocked() else main.postDelayed(this, 500)
        }
    }

    /** Once the service is off, Android refuses its windows, so late requests from a task that is ending are dropped. */
    private fun onMain(change: () -> Unit) = main.post { if (!closed) change() }

    fun status(title: String, detail: String) = onMain {
        result = null
        show(CardMessage(title, detail))
    }

    /** Shows a question and blocks the calling thread until the user answers. Interrupting the thread cancels it. */
    fun ask(title: String, detail: String, yes: String, no: String? = null, wantsText: Boolean = false): Reply {
        val future = CompletableFuture<Reply>()
        onMain {
            val question = CardMessage.Question(yes, no, wantsText) { accepted, text ->
                // The next step may take a moment, so the buttons go at once.
                if (future.complete(Reply(accepted, text))) show(CardMessage(title, detail))
            }
            show(CardMessage(title, detail, CardMessage.Mood.ASKING, question))
        }
        return future.get()
    }

    /** The last card of a run. It stays until the user closes it, except while the phone is locked. */
    fun finish(title: String, detail: String, failed: Boolean = false) = onMain {
        val close = CardMessage.Question(service.getString(R.string.close)) { _, _ ->
            result = null
            remove()
        }
        result = CardMessage(title, detail, if (failed) CardMessage.Mood.FAILED else CardMessage.Mood.DONE, close)
        showResult()
    }

    private fun showResult() {
        show(result ?: return)
        letSleep.run()
    }

    /** For when the phone is unlocked, or its screen comes on without having been locked. */
    fun showResultAgain() = onMain { if (card == null && !service.isLocked()) showResult() }

    fun dismiss() = onMain(::remove)

    /** Closes the last card of a run, but never a question or a task's progress. */
    fun dismissResult() = onMain {
        result = null
        if (message.mood == CardMessage.Mood.DONE || message.mood == CardMessage.Mood.FAILED) remove()
    }

    /** For when the service is switched off. Call on the main thread. */
    fun close() {
        remove()
        closed = true
    }

    private fun remove() {
        card?.let(windows::removeView)
        card = null
    }

    /** Makes the card invisible for a screenshot. Returns once the change has been drawn. */
    fun hide() = changeAndWait { it.alpha = 0f }

    fun unhide() = onMain { card?.alpha = 1f }

    /** Lets the agent's own gestures pass through to the app underneath. Returns once the change has been drawn. */
    fun stepAside() = changeAndWait {
        it.gotInTheWay = false
        it.agentIsTouching = true
        setFlag(LayoutParams.FLAG_NOT_TOUCHABLE, true)
    }

    /** True if a gesture made since [stepAside] hit the card instead of the app. */
    fun gotInTheWay() = card?.gotInTheWay == true

    fun stepBack() = onMain {
        card?.agentIsTouching = false
        setFlag(LayoutParams.FLAG_NOT_TOUCHABLE, false)
    }

    private fun changeAndWait(change: (OverlayCard) -> Unit) {
        val drawn = CountDownLatch(1)
        onMain {
            val card = card
            if (card == null) {
                drawn.countDown()
            } else {
                change(card)
                card.viewTreeObserver.registerFrameCommitCallback { drawn.countDown() }
                card.invalidate()
            }
        }
        drawn.await(1, TimeUnit.SECONDS)
        Thread.sleep(50) // The display and the input system pick the frame up slightly later.
    }

    private fun show(message: CardMessage) {
        if (card == null && service.isLocked()) return service.phoneLocked()
        this.message = message
        if (card == null) create()
        setFlag(LayoutParams.FLAG_KEEP_SCREEN_ON, true)
        main.removeCallbacks(letSleep)
        // After that the phone's own screen timeout counts again, rather than staying unlocked until someone answers.
        if (message.question != null) main.postDelayed(letSleep, ANSWER_TIME_MS)
        setFlag(LayoutParams.FLAG_NOT_FOCUSABLE, message.question?.wantsText != true)
    }

    private fun create() {
        val card = OverlayCard(service) { card ->
            CardContent(message, onStop = { service.stopTask() }, onScrollArea = { card.scrollArea = it })
        }
        card.onDrag = ::place
        card.onScreenChange = { place() }
        card.onCovered = { place(-it) } // Keeps the answer field in sight.
        params.flags = params.flags and LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        params.y = 0
        this.card = card
        place(add = true)
        main.removeCallbacks(watchLock)
        main.post(watchLock)
    }

    private fun barHeights() = windows.maximumWindowMetrics.windowInsets.getInsets(WindowInsets.Type.systemBars())

    /** Moves the card down by [distance], but keeps it on the screen, and no wider than is comfortable to read. */
    private fun place(distance: Int = 0, add: Boolean = false) {
        val card = card ?: return
        val screen = windows.maximumWindowMetrics.bounds
        val bars = barHeights()
        val lowest = screen.height() - bars.bottom - card.height
        val density = service.resources.displayMetrics.density
        // Long texts scroll, so that the app underneath stays in sight.
        val room = screen.height() - bars.top - bars.bottom
        card.maxHeight = minOf(room, maxOf(room * 2 / 3, (MIN_ROOM_DP * density).toInt()))
        params.width = minOf(screen.width(), (MAX_WIDTH_DP * density).toInt())
        params.y = (params.y + distance).coerceIn(bars.top, maxOf(bars.top, lowest))
        if (!add) return windows.updateViewLayout(card, params)
        try {
            windows.addView(card, params)
        } catch (_: WindowManager.BadTokenException) {
            this.card = null
            service.cardRefused()
        }
    }

    private fun setFlag(flag: Int, on: Boolean) {
        val flags = if (on) params.flags or flag else params.flags and flag.inv()
        if (flags == params.flags) return
        params.flags = flags
        card?.let { windows.updateViewLayout(it, params) }
    }

    private companion object {
        const val MAX_WIDTH_DP = 480
        const val MIN_ROOM_DP = 340
        const val ANSWER_TIME_MS = 120_000L
    }
}
