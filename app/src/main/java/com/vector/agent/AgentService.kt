package com.vector.agent

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Path
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.text.InputType
import android.view.Display
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.EditorInfo
import androidx.annotation.RequiresApi
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** The app's hands and eyes. Everything except the lifecycle callbacks is called from the agent's own thread. */
class AgentService : AccessibilityService() {

    lateinit var overlay: Overlay
        private set

    @Volatile private var lastChangeAt = 0L

    private class Message(val text: String, val at: Long)
    private class Click(val node: AccessibilityNodeInfo?, val at: Long)

    /** The last thing that an app said was pressed. */
    @Volatile private var lastClick: Click? = null
    @Volatile private var lastMessage: Message? = null
    private var cardWindow = -1
    private var agent: Agent? = null

    private val screenSwitch = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) phoneLocked() else overlay.showResultAgain()
        }
    }

    override fun onServiceConnected() {
        overlay = Overlay(this)
        val switches = IntentFilter(Intent.ACTION_SCREEN_OFF).apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT) // The phone was unlocked.
        }
        registerReceiver(screenSwitch, switches)
        instance = this
        RunLog.notifyChange()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (event.eventType in CLICKS) {
            if (event.packageName != packageName) lastClick = Click(event.source, event.eventTime)
            return // Nothing on the screen has changed yet.
        }
        if (event.eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED) {
            // Notifications come this way too, but those are for the owner.
            if (event.className?.endsWith("Toast") == true && event.packageName != packageName) {
                lastMessage = Message(event.text.joinToString(" "), event.eventTime)
            }
            return
        }
        if (event.packageName != packageName && !isAboutCard(event)) lastChangeAt = SystemClock.uptimeMillis()
    }

    /**
     * True if the app itself says that [target], or the thing it is in, was pressed after [since]. Not every app or page
     * says so, which means that false proves nothing.
     */
    fun tookPress(target: AccessibilityNodeInfo, since: Long): Boolean {
        val clicked = lastClick?.takeIf { it.at >= since }?.node ?: return false
        return clicked == target || clicked in ancestors(target) || target in ancestors(clicked)
    }

    /** The short message that an app showed after [since], which is often gone before the next look at the screen. */
    fun messageAfter(since: Long): String? = lastMessage?.takeIf { it.at >= since }?.text?.ifBlank { null }

    /**
     * Events about windows as a whole don't name an app, so the floating card's own have to be told apart by window.
     * Android reports the card as gone whenever it lets touches through, so its window has to be remembered.
     */
    private fun isAboutCard(event: AccessibilityEvent): Boolean {
        if (event.eventType != AccessibilityEvent.TYPE_WINDOWS_CHANGED) return false
        windows.find { it.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }?.let { cardWindow = it.id }
        return event.windowId == cardWindow
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        stopTask()
        if (::overlay.isInitialized) {
            unregisterReceiver(screenSwitch)
            overlay.close()
        }
        RunLog.notifyChange()
        return super.onUnbind(intent)
    }

    fun startTask(config: Config, task: String) {
        // A second tap on Start can arrive before the first one shows, and mustn't end the task that it began.
        if (agent?.isWorking == true || !Settings(this).hasAgreed(config)) return
        stopTask()
        watchScreen(true)
        agent = Agent(this, config, task).also { it.start() }
    }

    fun stopTask(why: Agent.Outcome = Agent.STOPPED) {
        agent?.cancel(why)
        agent = null
        watchScreen(false)
    }

    /**
     * The task waits until the owner is back. The card goes, because it floats above the lock screen too, where anyone
     * could read it or answer a question.
     */
    fun phoneLocked() {
        agent?.pause()
        watchScreen(false)
        overlay.dismiss()
    }

    /** Called by [waiting] itself once the phone is unlocked, by which time it may have been stopped. */
    fun phoneUnlocked(waiting: Agent) = mainExecutor.execute {
        if (agent === waiting) watchScreen(true)
    }

    /** A task keeps the settings it started with, so it has to end for new ones to count. */
    fun settingsChanged() {
        if (agent?.uses(Settings(this).config()) == false) stopTask(Agent.NEW_SETTINGS)
    }

    /** Called by [ended] itself, by which time another task may have taken its place. */
    fun taskEnded(ended: Agent) = mainExecutor.execute {
        if (agent === ended) stopTask()
    }

    /**
     * Android takes the right to show the card away a moment before it says that the service is off, and may not give it
     * at all to one that was switched off and on in quick succession. Without the card there is no way to stop a task.
     */
    fun cardRefused() = stopTask(Agent.NO_CARD)

    /** Switches the service off in Android's settings. Only the owner can switch it back on. */
    fun turnOff() {
        stopTask()
        disableSelf()
    }

    /** Between tasks the service asks Android for nothing, so it isn't told what happens in other apps. */
    private fun watchScreen(on: Boolean) {
        val info = serviceInfo ?: return
        val readWindows = AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        info.eventTypes = if (on) CLICKS.fold(SCREEN_CHANGES, Int::or) or AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED else 0
        info.flags = if (on) info.flags or readWindows else info.flags and readWindows.inv()
        serviceInfo = info
        // Android also keeps a copy of the screen's contents in this app's memory, which takes events of its own.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) setCacheEnabled(on)
        lastChangeAt = SystemClock.uptimeMillis()
    }

    // --- Where the phone is ---

    fun isLocked(): Boolean =
        getSystemService(KeyguardManager::class.java).isKeyguardLocked || !getSystemService(PowerManager::class.java).isInteractive

    /** Even if it is only half of a split screen. The floating card belongs to this app too, but isn't an app window. */
    fun ownAppInFront(): Boolean = windows.any {
        it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.root?.packageName == packageName
    }

    /**
     * True when Android won't say what is in the window in front. It does that for its permission requests, and for
     * screens that apps mark as sensitive, so that only the owner can answer them. For a moment it is also true of an
     * app that is starting up. No windows at all, not even the card's, means that Android isn't telling, so nothing is known.
     */
    fun screenIsHidden(): Boolean = windows.let { all ->
        all.isEmpty() || all.any { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isActive && it.root == null }
    }

    /** True when an app in sight doesn't allow screenshots. Before Android 14 only the picture itself shows that. */
    fun hasSecureWindow(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
        windows.any { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && isSecure(it.id) }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun isSecure(window: Int): Boolean {
        val future = CompletableFuture<Boolean>()
        takeScreenshotOfWindow(window, { it.run() }, object : TakeScreenshotCallback {
            override fun onSuccess(result: ScreenshotResult) {
                result.hardwareBuffer.close()
                future.complete(false)
            }

            override fun onFailure(errorCode: Int) {
                future.complete(errorCode == ERROR_TAKE_SCREENSHOT_SECURE_WINDOW)
            }
        })
        return try {
            future.get(3, TimeUnit.SECONDS)
        } catch (_: TimeoutException) {
            false
        }
    }

    /** True when the agent must not touch what is in front now, whatever was there when the model last looked. */
    fun isOwnersScreen(): Boolean =
        screenIsHidden() || ownAppInFront() || Risk.isOwnerOnly(frontPackage().orEmpty())

    fun goHome() {
        performGlobalAction(GLOBAL_ACTION_HOME)
        repeat(20) {
            Thread.sleep(150)
            // Right after a task starts, Android takes a moment to list any windows at all.
            val listed = windows.any { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isActive }
            if (listed && !ownAppInFront()) return
        }
    }

    // --- Seeing ---

    /**
     * Waits for the screen to have content and stop changing, but not forever: some screens animate constantly.
     * An app that is starting up is quiet too, but its window is still empty, or can't be read yet. A window that
     * Android hides looks just the same, so both get the longer wait.
     *
     * @param actedAt when the last step began. A busy phone can take a moment to react, and until then the old screen
     * looks settled.
     */
    fun waitUntilSettled(actedAt: Long = 0) {
        val start = SystemClock.uptimeMillis()
        Thread.sleep(400)
        while (true) {
            val now = SystemClock.uptimeMillis()
            val hasContent = (rootInActiveWindow?.childCount ?: 0) > 0
            val reacted = lastChangeAt >= actedAt || now - actedAt >= 1_500
            if (hasContent && reacted && now - lastChangeAt >= 500) return
            if (ownAppInFront()) return
            if (now - start >= if (hasContent) 4_000 else 8_000) return
            Thread.sleep(100)
        }
    }

    /** Captures the display without the overlay in it. Null when Android refuses. */
    fun screenshot(): Bitmap? {
        try {
            overlay.hide()
            repeat(4) {
                when (val result = capture()) {
                    is Bitmap -> return result
                    ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> Thread.sleep(400)
                    else -> return null
                }
            }
            return null
        } finally {
            overlay.unhide()
        }
    }

    /** Returns a [Bitmap], or the error code Android gave. */
    private fun capture(): Any {
        val future = CompletableFuture<Any>()
        takeScreenshot(Display.DEFAULT_DISPLAY, { it.run() }, object : TakeScreenshotCallback {
            override fun onSuccess(result: ScreenshotResult) {
                val bitmap = result.hardwareBuffer.use { buffer ->
                    val shared = Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)
                    shared?.copy(Bitmap.Config.ARGB_8888, false).also { shared?.recycle() }
                }
                future.complete(bitmap ?: ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR)
            }

            override fun onFailure(errorCode: Int) {
                future.complete(errorCode)
            }
        })
        return try {
            future.get(6, TimeUnit.SECONDS)
        } catch (_: TimeoutException) {
            ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR
        }
    }

    // --- Touching ---

    /** One part of a touch: the finger stays in a place or moves in a line, for so long. */
    private class Stroke(val path: Path, val durationMs: Long)

    private fun stay(x: Int, y: Int, durationMs: Long) = Stroke(Path().apply { moveTo(x.toFloat(), y.toFloat()) }, durationMs)

    private fun move(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long) = Stroke(
        Path().apply {
            moveTo(x1.toFloat(), y1.toFloat())
            lineTo(x2.toFloat(), y2.toFloat())
        },
        durationMs,
    )

    fun tap(x: Int, y: Int, holdMs: Long = 60): Boolean = gesture(stay(x, y, holdMs))

    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int): Boolean = gesture(move(x1, y1, x2, y2, durationMs = 450))

    /** Where a swipe can start without Android taking it for its own gesture for "back" or "home", or for opening the notifications. */
    fun awayFromEdges(x: Int, y: Int): Pair<Int, Int> {
        val display = getSystemService(WindowManager::class.java).maximumWindowMetrics
        val edges = display.windowInsets.getInsets(WindowInsets.Type.systemGestures())
        val width = display.bounds.width()
        val height = display.bounds.height()
        return x.coerceIn(edges.left + 1, maxOf(edges.left + 1, width - edges.right - 2)) to
            y.coerceIn(edges.top + 1, maxOf(edges.top + 1, height - edges.bottom - 2))
    }

    /** Apps let go of their contents only after a moment's hold, and look for where to drop them only once the finger rests. */
    fun drag(x1: Int, y1: Int, x2: Int, y2: Int): Boolean =
        gesture(stay(x1, y1, durationMs = 800), move(x1, y1, x2, y2, durationMs = 900), stay(x2, y2, durationMs = 400))

    private fun gesture(vararg strokes: Stroke): Boolean {
        try {
            repeat(3) {
                overlay.stepAside()
                val completed = dispatch(strokes)
                if (!overlay.gotInTheWay()) return completed
                Thread.sleep(200)
            }
            return false
        } finally {
            overlay.stepBack()
        }
    }

    /** The finger stays down from one stroke to the next. */
    private fun dispatch(strokes: Array<out Stroke>): Boolean {
        var last: GestureDescription.StrokeDescription? = null
        return strokes.withIndex().all { (i, stroke) ->
            val more = i < strokes.lastIndex
            val next = last?.continueStroke(stroke.path, 0, stroke.durationMs, more)
                ?: GestureDescription.StrokeDescription(stroke.path, 0, stroke.durationMs, more)
            last = next
            val until = SystemClock.uptimeMillis() + stroke.durationMs
            val completed = dispatch(next)
            // A finger that only rests has nothing to report, so Android calls that part complete as soon as it has begun.
            if (completed && more) Thread.sleep((until - SystemClock.uptimeMillis()).coerceAtLeast(0))
            completed
        }
    }

    private fun dispatch(stroke: GestureDescription.StrokeDescription): Boolean {
        val future = CompletableFuture<Boolean>()
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val accepted = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                future.complete(true)
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                future.complete(false)
            }
        }, null)
        return accepted && try {
            future.get(stroke.duration + 3_000, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            false
        }
    }

    /** Clicks through the accessibility API, for elements that take no notice of a touch. */
    fun clickNode(node: AccessibilityNodeInfo, long: Boolean): Boolean =
        if (long) node.isLongClickable && node.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)
        else node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)

    /** The same for elements that a finger couldn't reach (under the keyboard, say). */
    fun clickParent(node: AccessibilityNodeInfo): Boolean {
        var current: AccessibilityNodeInfo? = node
        while (current != null) {
            if (current.isClickable) return current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            current = current.parent
        }
        return false
    }

    // --- Typing ---

    fun focusedField(): AccessibilityNodeInfo? =
        findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }

    fun textIn(field: AccessibilityNodeInfo): String = if (field.isShowingHintText) "" else field.text?.toString().orEmpty()

    /** Makes [field] say [whole], which ends in the new [text] if this is to [append] it to what was there. */
    fun typeInto(field: AccessibilityNodeInfo, whole: String, text: String, append: Boolean): Boolean {
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, whole)
        }
        if (!field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return typeAsKeyboard(text, append)
        Thread.sleep(250)
        // Some web and game-engine fields accept the action and ignore it, so check before trusting it.
        if (!append) return (field.refresh() && AppMatch.holds(field.text, text)) || typeAsKeyboard(text, append = false)
        val old = whole.dropLast(text.length)
        fun isUnchanged() = text.isNotBlank() && field.refresh() && textIn(field) == old
        if (!isUnchanged()) return true
        Thread.sleep(750)
        // Replaces all of it, so that nothing is there twice if the field was only slow.
        return !isUnchanged() || typeAsKeyboard(whole, append = false)
    }

    /** What the keyboard would type into now, also when the app doesn't describe that field. Always null before Android 13. */
    fun keyboardTarget(): EditorInfo? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        val method = inputMethod?.takeIf { it.currentInputStarted && it.currentInputConnection != null } ?: return null
        return method.currentInputEditorInfo?.takeIf { it.inputType != InputType.TYPE_NULL }
    }

    /** What is in that field around the cursor, as far as its app says. */
    fun textAtKeyboard(): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return ""
        return inputMethod?.currentInputConnection?.getSurroundingText(MAX_AROUND, MAX_AROUND, 0)?.text?.toString().orEmpty()
    }

    fun typeAsKeyboard(text: String, append: Boolean): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        val connection = inputMethod?.currentInputConnection ?: return false
        if (append) {
            // The tap on the field may have put the cursor in the middle of the text.
            connection.getSurroundingText(MAX_AROUND, MAX_AROUND, 0)?.takeIf { it.offset >= 0 }?.let {
                val end = it.offset + it.text.length
                connection.setSelection(end, end)
            }
        } else {
            connection.performContextMenuAction(android.R.id.selectAll)
        }
        connection.commitText(text, 1, null)
        Thread.sleep(250)
        return true
    }

    fun paste(field: AccessibilityNodeInfo, text: String, append: Boolean): Boolean {
        // Pasting replaces what is selected. Without a selection it goes where the cursor is, which a tap may have put anywhere.
        val end = textIn(field).length
        val replaced = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, if (append) end else 0)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, end)
        }
        field.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, replaced)
        val clipboard = getSystemService(ClipboardManager::class.java)
        clipboard.setPrimaryClip(ClipData.newPlainText("", text))
        val pasted = field.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        Thread.sleep(300)
        clipboard.clearPrimaryClip() // Don't leave it where other apps could read it later.
        return pasted
    }

    /** True when the keyboard's enter key might send what is in [field]. Before Android 13 only the field's name tells. */
    fun enterMaySend(field: AccessibilityNodeInfo): Boolean {
        val onWebPage = isOnWebPage(field)
        if (!onWebPage && isBrowser(field.packageName)) return false // The address bar. Where it leads is checked separately.
        val options = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) null else inputMethod?.currentInputEditorInfo?.imeOptions
        return Risk.enterMaySend(options, onWebPage, fieldName(field))
    }

    /** True when [text] in [field] can open a web page: in a browser's address bar, or in a search box that takes addresses. */
    fun opensAddresses(field: AccessibilityNodeInfo, text: String): Boolean = !isOnWebPage(field) &&
        (isBrowser(field.packageName) || (Risk.isSearchField(fieldName(field)) && text.any { it in "/?" }))

    fun isOnWebPage(node: AccessibilityNodeInfo) = ancestors(node).any { it.className?.contains("WebView") == true }

    /**
     * Every address that a browser shows around the page that [field] is on. A page chooses its own title, which may pose
     * as an address, but it can't keep the browser from showing the real one too.
     */
    fun sitesAround(field: AccessibilityNodeInfo, screen: ScreenContent): Set<String> {
        if (!isBrowser(field.packageName)) return emptySet()
        return screen.elements.filter { it.node.windowId == field.windowId }.mapNotNull { element ->
            val site = Risk.typedAddress(element.label.removePrefix("hint: "))?.let(Risk::siteOf)
            site?.takeIf { ('.' in it || it == "localhost") && !isOnWebPage(element.node) }
        }.toSet()
    }

    /** What the owner knows an app as. */
    fun appName(packageName: String): String = try {
        Untrusted.oneLine(packageManager.getApplicationLabel(packageManager.getApplicationInfo(packageName, 0)).toString())
    } catch (_: PackageManager.NameNotFoundException) {
        packageName
    }

    /** Browsers are the apps that open any web address. */
    fun isBrowser(name: CharSequence?): Boolean {
        val anyPage = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")).addCategory(Intent.CATEGORY_BROWSABLE)
        return packageManager.queryIntentActivities(anyPage, PackageManager.MATCH_ALL).any { it.activityInfo.packageName == name?.toString() }
    }

    /** Presses the keyboard's search, go or enter key. */
    fun submit(field: AccessibilityNodeInfo): Boolean {
        field.refresh()
        return field.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id) || submitAsKeyboard()
    }

    fun submitAsKeyboard(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        val method = inputMethod ?: return false
        val connection = method.currentInputConnection ?: return false
        connection.performEditorAction((method.currentInputEditorInfo?.imeOptions ?: 0) and EditorInfo.IME_MASK_ACTION)
        return true
    }

    // --- Opening things ---

    /** Returns null on success, or a message that helps the model try again. */
    fun openApp(name: String): String? {
        val wanted = name.trim()
        if (wanted.isEmpty()) return "Say which app to open in \"name\"."
        if (wanted == packageName || AppMatch.simplify(wanted) == AppMatch.simplify(getString(R.string.app_name))) {
            return "This app's own screens are off limits."
        }
        val launchers = packageManager
            .queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .filter { it.activityInfo.packageName != packageName }
            .map { it.loadLabel(packageManager).toString() to it.activityInfo }
        // Told to use the name in brackets, a model may give what is before them as well.
        val app = launchers.find { (_, app) -> app.packageName.equals(wanted.substringAfterLast('(').removeSuffix(")"), ignoreCase = true) } ?: run {
            val labels = AppMatch.find(wanted, launchers.map { it.first }).toSet()
            if (labels.isEmpty()) return "No app called \"$name\" is installed. Try the home screen, another name, or a website."
            val matches = launchers.filter { it.first in labels }.distinctBy { it.first to it.second.packageName }
            if (matches.size > 1) {
                val names = matches.take(8).joinToString { "${it.first} (${it.second.packageName})" }
                return "\"$name\" could be any of these apps: $names. Use the name in brackets. If the task doesn't say which one, ask the owner."
            }
            matches.single()
        }
        val intent = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setClassName(app.second.packageName, app.second.name)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        val before = appInFront()
        launch(intent, app.first)?.let { return it }
        waitForApp(app.second.packageName, before)
        return null
    }

    /** Not a card that the owner has just answered, which stays there for a moment. */
    private fun frontPackage() = rootInActiveWindow?.packageName?.toString()?.takeIf { it != packageName }

    private fun appInFront(): String? {
        repeat(10) {
            frontPackage()?.let { return it }
            Thread.sleep(100)
        }
        return null
    }

    /** A cold start can take seconds, during which the previous app still looks settled and ready. */
    private fun waitForApp(wanted: String, before: String?) {
        repeat(40) {
            val front = frontPackage()
            if (front == wanted || (front != null && before != null && front != before)) return
            Thread.sleep(150)
        }
    }

    /** @param url a complete http or https address. */
    fun openUrl(url: String): String? {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val handler = packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
        val before = appInFront()
        launch(intent, "that address")?.let { return it }
        waitForApp(handler.orEmpty(), before)
        return null
    }

    private fun launch(intent: Intent, what: String): String? = try {
        startActivity(intent)
        null
    } catch (_: ActivityNotFoundException) {
        "Nothing on this phone can open $what."
    } catch (_: SecurityException) {
        "Android didn't allow opening $what."
    }

    companion object {
        private const val MAX_AROUND = 5_000
        private const val SCREEN_CHANGES = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
            AccessibilityEvent.TYPE_WINDOWS_CHANGED or
            AccessibilityEvent.TYPE_VIEW_SCROLLED
        private val CLICKS = setOf(AccessibilityEvent.TYPE_VIEW_CLICKED, AccessibilityEvent.TYPE_VIEW_LONG_CLICKED)

        /** Set while the user has the service turned on in Accessibility settings. */
        @Volatile var instance: AgentService? = null
            private set
    }
}
