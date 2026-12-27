package com.vector.agent

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Build
import android.text.InputType
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.accessibility.AccessibilityWindowInfo
import kotlin.math.roundToInt

/** Null if the numbers make no sense, as a web page can give any. */
internal fun percent(current: Float, min: Float, max: Float): Int? =
    ((current - min) / (max - min) * 100).takeIf { max > min && it.isFinite() }?.roundToInt()?.coerceIn(0, 100)

class UiElement(
    val id: Int,
    val node: AccessibilityNodeInfo,
    val bounds: Rect,
    val kind: String,
    val label: String,
    val states: List<String>,
    /** The clickable thing that a touch here presses, when that isn't this element itself. */
    val partOf: UiElement? = null,
    /** What the app's own code calls it, for things that don't say what they are. */
    val codeName: String = "",
    /** A field for a password, a code or the like. Its text is never read. */
    val isSecret: Boolean = false,
    /** What this is in, as numbers from the outside inwards. Things in the same container have the same beginning. */
    internal val path: List<Int> = emptyList(),
    /** How far a slider or a progress bar is, in percent. Not one of the [states], because a song or a download changes it all the time. */
    val level: Int? = null,
) {
    /** What a button such as "OK" says yes to. Empty for others. */
    var question = ""
        internal set

    /** The text field that this is, or that it is the hint or label of. */
    val field: UiElement? get() = if (kind == ScreenReader.FIELD) this else partOf?.field

    private val isButton get() = kind == "button" || kind == "switch" || kind == "checkbox"
    private val isPressed get() = isButton || kind == "icon" || kind == "item"

    /** Empty if neither the screen nor the app's code says what this is. */
    val name: String get() = label.ifEmpty { codeName }

    fun looksRisky(): Boolean = isRisky() || partOf?.looksRisky() == true

    /** What a text field contains says nothing about what tapping it does. */
    private fun isRisky() = kind != ScreenReader.FIELD && (Risk.looksRisky(label, isButton) || isRiskyInCode() || Risk.asksRisky(question))

    /** True if only the app's code says that this is risky, as with an icon, or a button in a language that isn't known here. */
    fun isRiskyInCode(): Boolean = isPressed && !Risk.looksRisky(label, isButton) && Risk.isRiskyCodeName(codeName, label.isNotEmpty())

    /** What the owner is asked about: this, or the button that it is part of. */
    val risk: UiElement get() = partOf?.takeIf { it.looksRisky() && it.name.isNotEmpty() }?.risk ?: this

    fun changesSecurity(): Boolean = partOf?.changesSecurity() == true || (kind != ScreenReader.FIELD &&
        (Risk.changesSecurity(label, isButton) || (isPressed && Risk.isSecurityCodeName(codeName)) || Risk.asksSecurity(question)))
}

/** The part of the screen that a window takes up. Windows with a higher [layer] are on top. */
class WindowArea(val id: Int, val bounds: Rect, val layer: Int)

/**
 * What the accessibility tree says is on screen.
 *
 * @param elements everything found, so that the app can check what a touch will hit.
 * @param keyboard the area the keyboard covers, if it is open.
 * @param windows every window on the screen except the floating card.
 * @param complete false when there was too much to read all of it.
 */
class ScreenContent(
    val app: String,
    val elements: List<UiElement>,
    val keyboard: Rect?,
    val windows: List<WindowArea> = emptyList(),
    val complete: Boolean = true,
) {
    val mentionsMoney: Boolean by lazy { elements.any { Risk.mentionsMoney(it.label) } }

    /** What may be amounts of money, in the order in which they appear, so that two of them trading places shows as well. */
    val amounts: List<String> by lazy { elements.flatMap { Risk.amounts(it.label) } }

    /** Text that reads like orders to an AI, if there is any. It may be spread over several elements. */
    val orders: String? by lazy {
        elements.firstNotNullOfOrNull { Untrusted.ordersIn(it.label) } ?: Untrusted.ordersIn(elements.joinToString(" ") { it.label })
    }

    /** The part of [elements] that the model is told about. */
    val listed: List<UiElement> = elements.take(MAX_LISTED)

    fun find(id: Int): UiElement? = listed.getOrNull(id - 1)

    /** The smallest element under a point, used to name what a coordinate tap will hit. Windows on top come first. */
    fun at(x: Int, y: Int): UiElement? {
        val here = elements.filter { it.bounds.contains(x, y) }
        val top = here.maxOfOrNull(::layerOf)
        return here.filter { layerOf(it) == top }.minByOrNull { it.bounds.width().toLong() * it.bounds.height() }
    }

    /**
     * What a sideways swipe from a point would push out of a list that only moves up and down, if anything. Many apps
     * archive or delete it then.
     */
    fun listRow(x: Int, y: Int): UiElement? {
        val element = at(x, y) ?: return null
        val nodes = sequenceOf(element.node) + ancestors(element.node)
        if (element.kind == ScreenReader.FIELD || nodes.none { it.isClickable || it.isLongClickable }) return null
        return element.takeIf { nodes.firstNotNullOfOrNull(::movesSideways) != true }
    }

    /**
     * Everything that a touch at a point might press if it is meant for [target]. Which of two overlapping things is on
     * top can't always be told. What [target] is part of doesn't get the touch, and nor does anything in a window below.
     */
    fun hits(x: Int, y: Int, target: UiElement?): List<UiElement> {
        val here = elements.filter { it.bounds.contains(x, y) }
        if (target == null) return here
        val around = ancestors(target.node).toSet()
        val layer = layerOf(target)
        return here.filter { it !== target && it.node !in around && layerOf(it) >= layer } + target
    }

    /** What lies over [target] at a point, such as a notification that popped up. It would get the touch instead. */
    fun over(target: UiElement, x: Int, y: Int): UiElement? = at(x, y)?.takeIf { layerOf(it) > layerOf(target) }

    private fun layerOf(element: UiElement): Int = windows.find { it.id == element.node.windowId }?.layer ?: 0

    /**
     * True when something that wasn't on the screen in [before] is now at a point, such as a dialog that has just opened.
     * It would get a touch that was meant for [target], or for whatever the model saw there.
     */
    fun isCovered(x: Int, y: Int, target: UiElement?, before: ScreenContent): Boolean {
        val newWindow = windows.any { window ->
            window.bounds.contains(x, y) && window.id != target?.node?.windowId &&
                before.windows.none { it.id == window.id && it.bounds.contains(x, y) }
        }
        if (newWindow) return true
        val arrivals = elements.filter { it.bounds.contains(x, y) && it !== target && before.elements.none(it::isSameAs) }
        if (arrivals.isEmpty() || target == null) return arrivals.isNotEmpty()
        // What the target is part of, and what is part of it, move and change along with it.
        val around = ancestors(target.node).toSet()
        return arrivals.any { it.node !in around && target.node !in ancestors(it.node) }
    }

    private companion object {
        const val MAX_LISTED = 150
    }
}

/** Whether a container moves sideways or only up and down. Null if it doesn't move, or doesn't say. */
fun movesSideways(node: AccessibilityNodeInfo): Boolean? {
    if (!node.isScrollable) return null
    val actions = node.actionList
    val type = node.className?.toString().orEmpty()
    return when {
        SIDEWAYS.any(actions::contains) || "Horizontal" in type || "Pager" in type -> true
        UP_AND_DOWN.any(actions::contains) -> false
        else -> node.collectionInfo?.let { it.rowCount == 1 && it.columnCount != 1 }
    }
}

private val SIDEWAYS = listOf(
    AccessibilityAction.ACTION_SCROLL_LEFT, AccessibilityAction.ACTION_SCROLL_RIGHT,
    AccessibilityAction.ACTION_PAGE_LEFT, AccessibilityAction.ACTION_PAGE_RIGHT,
)
private val UP_AND_DOWN = listOf(
    AccessibilityAction.ACTION_SCROLL_UP, AccessibilityAction.ACTION_SCROLL_DOWN,
    AccessibilityAction.ACTION_PAGE_UP, AccessibilityAction.ACTION_PAGE_DOWN,
)

fun ancestors(node: AccessibilityNodeInfo): Sequence<AccessibilityNodeInfo> = generateSequence(node.parent) { it.parent }

/** What a text field is for, by everything that says so except the text in it. */
fun fieldName(field: AccessibilityNodeInfo): String = Untrusted.oneLine(
    listOfNotNull(
        field.hintText,
        field.contentDescription,
        field.text?.takeIf { field.isShowingHintText },
        field.labeledBy?.text,
        Risk.codeName(field.viewIdResourceName),
    ).joinToString(" "),
)

/** True for fields that only the owner should fill in, including passwords that an app shows, and codes it doesn't mark as secret. */
fun isSecret(node: AccessibilityNodeInfo): Boolean = node.isPassword ||
    (node.isEditable && (isPasswordType(node.inputType) || Risk.isAboutSecret(fieldName(node))))

/** Not the "visible password" type, which many apps use only to switch off suggestions. */
private fun isPasswordType(type: Int) = when (type and (InputType.TYPE_MASK_CLASS or InputType.TYPE_MASK_VARIATION)) {
    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
    InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD,
    -> true
    else -> false
}

private fun UiElement.isSameAs(other: UiElement): Boolean = node == other.node ||
    (kind == other.kind && if (label.isEmpty()) other.label.isEmpty() && bounds == other.bounds else Risk.sameLabel(label, other.label))

/** Flattens the accessibility tree of the visible windows into a short numbered list. */
class ScreenReader(private val service: AccessibilityService) {
    private val found = ArrayList<UiElement>()
    private var visited = 0
    private var complete = true
    private var screen = Rect()
    private var refreshNodes = false

    /** What [visit] is inside of, by the order in which it got there. */
    private val path = ArrayList<Int>()

    /**
     * @param fresh asks the apps themselves. Otherwise Android may answer with what it remembers from before the last
     * change, because apps report those with a delay.
     */
    fun read(width: Int, height: Int, fresh: Boolean = false): ScreenContent {
        val canForget = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        if (fresh && canForget) service.clearCache()
        refreshNodes = fresh && !canForget
        found.clear()
        path.clear()
        visited = 0
        complete = true
        screen = Rect(0, 0, width, height)

        val windows = service.windows
        val active = service.rootInActiveWindow
        val roots = windows.filter(::isRelevant).mapNotNull { it.root }.ifEmpty { listOfNotNull(active) }
        roots.forEach { visit(it, depth = 0, labelTaken = false, inside = null) }
        val texts = found.filter { it.kind != FIELD && it.partOf == null && it.label.isNotEmpty() && !it.node.isClickable }.map { Text(it.id, it.path, it.label) }
        found.filter { it.kind != FIELD && Risk.isPlainYes(it.label) }.forEach { it.question = questionAround(it.id, it.path, texts) }

        val areas = windows
            .filter { it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
            .map { window -> WindowArea(window.id, Rect().also(window::getBoundsInScreen), window.layer) }
        return ScreenContent(active?.packageName?.toString().orEmpty(), found.toList(), keyboard(), areas, complete)
    }

    /** Null too when it claims most of the screen: some keyboards report a window much larger than what they draw. */
    fun keyboard(): Rect? = service.windows
        .find { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        ?.let { window -> Rect().also(window::getBoundsInScreen) }
        ?.takeIf { !it.isEmpty && it.top > service.resources.displayMetrics.heightPixels / 4 }

    /** App windows, plus system ones such as dialogs, the notification shade, and notifications that pop up over an app. */
    private fun isRelevant(window: AccessibilityWindowInfo) = when (window.type) {
        AccessibilityWindowInfo.TYPE_APPLICATION -> true
        AccessibilityWindowInfo.TYPE_SYSTEM -> window.isActive || window.isFocused || !isBar(Rect().also(window::getBoundsInScreen))
        else -> false
    }

    /** The status bar and the navigation bar, which can also be at the side, are always there and have nothing to press. */
    private fun isBar(area: Rect) = area.height() < screen.height() * 0.08 || area.width() < screen.width() * 0.3

    /**
     * @param labelTaken true when an ancestor already shows this subtree's text as its own label.
     * @param inside the nearest clickable ancestor.
     */
    private fun visit(node: AccessibilityNodeInfo, depth: Int, labelTaken: Boolean, inside: UiElement?) {
        if (depth > MAX_DEPTH || ++visited > MAX_NODES) {
            complete = false
            return
        }
        if (refreshNodes && !node.refresh()) return
        if (!node.isVisibleToUser) return

        val place = visited
        val actionable = node.isClickable || node.isLongClickable || node.isEditable || node.isCheckable
        val own = ownLabel(node)
        val borrowed = if (actionable && own.isEmpty()) descendantText(node) else ""
        val label = own.ifEmpty { borrowed }
        val worthListing = actionable || node.isScrollable || (own.isNotEmpty() && !labelTaken)

        var button = inside
        if (worthListing) {
            val bounds = Rect().also(node::getBoundsInScreen)
            if (bounds.intersect(screen) && bounds.width() > 2 && bounds.height() > 2) {
                val element = UiElement(
                    found.size + 1, node, bounds, kind(node), label, states(node), inside.takeUnless { node.isClickable },
                    Risk.codeName(node.viewIdResourceName), isSecret(node), path.toList(),
                    node.rangeInfo?.let { percent(it.current, it.min, it.max) },
                )
                found += element
                if (node.isClickable) button = element
            }
        }
        path += place
        for (i in 0 until node.childCount) {
            node.getChild(i)?.let { visit(it, depth + 1, labelTaken || borrowed.isNotEmpty(), button) }
        }
        path.removeAt(path.lastIndex)
    }

    private fun ownLabel(node: AccessibilityNodeInfo): String {
        if (isSecret(node)) return clean(node.hintText ?: node.contentDescription).ifEmpty { "password" }
        val text = clean(node.text)
        val description = clean(node.contentDescription)
        return when {
            node.isEditable && node.isShowingHintText -> "hint: " + text.ifEmpty { clean(node.hintText) }
            text.isEmpty() -> description.ifEmpty { clean(node.hintText) }
            else -> text
        }
    }

    private fun descendantText(node: AccessibilityNodeInfo): String {
        val parts = LinkedHashSet<String>()
        fun collect(current: AccessibilityNodeInfo, depth: Int) {
            for (i in 0 until current.childCount) {
                if (parts.size >= 6 || depth > 8 || ++visited > MAX_NODES) return
                val child = current.getChild(i) ?: continue
                if (!child.isVisibleToUser || child.isClickable) continue
                ownLabel(child).takeIf { it.isNotEmpty() }?.let(parts::add)
                collect(child, depth + 1)
            }
        }
        collect(node, 0)
        return clean(parts.joinToString(" | "))
    }

    private fun kind(node: AccessibilityNodeInfo): String {
        val type = node.className?.toString()?.substringAfterLast('.').orEmpty()
        return when {
            node.isEditable -> FIELD
            node.isCheckable -> if ("Switch" in type || "Toggle" in type) "switch" else "checkbox"
            "Button" in type -> "button"
            node.isClickable || node.isLongClickable -> if ("Image" in type) "icon" else "item"
            node.isScrollable -> "scroll area"
            "Image" in type -> "image"
            else -> "text"
        }
    }

    private fun states(node: AccessibilityNodeInfo) = buildList {
        if (node.isCheckable) add(if (node.isChecked) "on" else "off")
        if (node.isSelected) add("selected")
        if (node.isFocused && node.isEditable) add("focused")
        if (isSecret(node)) add("password")
        if (!node.isEnabled) add("disabled")
        if (node.isScrollable && node.isClickable) add("scrollable")
    }

    private fun clean(text: CharSequence?): String {
        val flat = Untrusted.oneLine(text?.toString().orEmpty())
        return if (flat.length > MAX_LABEL) flat.take(MAX_LABEL) + "…" else flat
    }

    companion object {
        const val FIELD = "field"
        private const val MAX_DEPTH = 60
        private const val MAX_NODES = 4_000
        private const val MAX_LABEL = 1_000 // The model is sent less than this, but the checks need to see prices near the end.
        private const val MAX_QUESTION = 300

        /** @param order counts from the top of the screen's contents to the end. */
        internal class Text(val order: Int, val path: List<Int>, val text: String)

        /**
         * The text around a button: as much as there can be in one question. In a dialog that is all of it. On a full page
         * it is what shares a small container with the button. Browsers often don't tell what those are, and then it is
         * what comes just before the button.
         */
        internal fun questionAround(order: Int, path: List<Int>, texts: List<Text>): String {
            var question = ""
            for (size in path.size downTo 1) {
                val container = path.take(size)
                val inside = texts.filter { it.path.take(size) == container }
                val length = inside.sumOf { it.text.length + 1 }
                if (length > MAX_QUESTION) return question.ifEmpty { nearest(order, inside) }
                question = inside.joinToString(" ") { it.text }
            }
            return question
        }

        private fun nearest(order: Int, texts: List<Text>): String {
            val (before, after) = texts.partition { it.order < order }
            return (before.joinToString(" ") { it.text }.takeLast(MAX_QUESTION) + " " + after.joinToString(" ") { it.text }.take(MAX_QUESTION / 3)).trim()
        }
    }
}
