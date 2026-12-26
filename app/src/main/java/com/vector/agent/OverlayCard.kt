package com.vector.agent

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import kotlin.math.abs

/**
 * The card's root view. While the agent is making a gesture it ignores touches, but remembers that one arrived.
 * Otherwise the owner can drag it up and down, because it may cover something they need to reach.
 */
@SuppressLint("ViewConstructor") // Made in code only.
class OverlayCard(context: Context, content: @Composable (OverlayCard) -> Unit) : FrameLayout(context) {
    @Volatile var agentIsTouching = false
    @Volatile var gotInTheWay = false

    /** Called with the distance in pixels, downwards positive. */
    var onDrag: ((Int) -> Unit)? = null

    /** Called when the phone is turned, for example. */
    var onScreenChange: (() -> Unit)? = null

    /** Called with how many pixels of the card the keyboard covers, when it does. */
    var onCovered: ((Int) -> Unit)? = null

    /** Where the owner can scroll through a long text, in the card's own pixels. Dragging there doesn't move the card. */
    var scrollArea: () -> Rect? = { null }

    var maxHeight = Int.MAX_VALUE

    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var lastY = 0f
    private var scrolling = false
    private val life = CardLife()

    init {
        setViewTreeLifecycleOwner(life)
        setViewTreeSavedStateRegistryOwner(life)
        addView(ComposeView(context).apply { setContent { content(this@OverlayCard) } })
    }

    override fun onAttachedToWindow() {
        life.registry.currentState = Lifecycle.State.RESUMED
        super.onAttachedToWindow()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        life.registry.currentState = Lifecycle.State.DESTROYED
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        onScreenChange?.invoke()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val room = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) maxHeight else MeasureSpec.getSize(heightMeasureSpec)
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(minOf(room, maxHeight), MeasureSpec.AT_MOST))
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        val covered = insets.getInsets(WindowInsets.Type.ime()).bottom
        if (covered > 0) post { onCovered?.invoke(covered) } // Moving the window has to wait until this layout is over.
        return super.onApplyWindowInsets(insets)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (!agentIsTouching) return super.dispatchTouchEvent(event)
        gotInTheWay = true
        return true
    }

    /** Takes over from the button under the finger once it is clear that this is a drag. */
    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            lastY = event.rawY
            scrolling = scrollArea()?.contains(Offset(event.x, event.y)) == true
        }
        return event.actionMasked == MotionEvent.ACTION_MOVE && !scrolling && abs(event.rawY - lastY) > slop
    }

    @SuppressLint("ClickableViewAccessibility") // Tapping the card itself does nothing.
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_MOVE) {
            onDrag?.invoke((event.rawY - lastY).toInt())
            lastY = event.rawY
        }
        return true
    }

    /** Compose expects an activity to provide these. The card floats over other apps, so it has none. */
    private class CardLife : LifecycleOwner, SavedStateRegistryOwner {
        val registry = LifecycleRegistry(this)
        private val saved = SavedStateRegistryController.create(this).apply { performRestore(null) }
        override val lifecycle get() = registry
        override val savedStateRegistry get() = saved.savedStateRegistry
    }
}
