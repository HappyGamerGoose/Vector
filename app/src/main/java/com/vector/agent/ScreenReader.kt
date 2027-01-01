package com.vector.agent

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Build
import android.text.InputType
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.EditorInfo
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Null if the numbers make no sense, as a web page can give any. */
internal fun percent(current: Float, min: Float, max: Float): Int? =
    ((current - min) / (max - min) * 100).takeIf { max > min && it.isFinite() }?.roundToInt()?.coerceIn(0, 100)

/**
 * The place in an area that is nearest to its middle, and isn't [taken]. Null if all of them are.
 *
 * @param x the first and the last column.
 * @param y the first and the last row.
 */
internal fun freePlace(x: IntRange, y: IntRange, taken: (Int, Int) -> Boolean): Pair<Int, Int>? {
    fun steps(range: IntRange) = PLACES.map { range.first + ((range.last - range.first) * it).roundToInt() }
    val (middleX, middleY) = steps(x)[0] to steps(y)[0]
    return steps(x).flatMap { column -> steps(y).map { column to it } }
        .sortedBy { (column, row) -> hypot((column - middleX).toDouble(), (row - middleY).toDouble()) }
        .find { (column, row) -> !taken(column, row) }
}

private val PLACES = listOf(0.5, 0.4, 0.6, 0.3, 0.7, 0.2, 0.8, 0.1, 0.9)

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
    internal val isPressed get() = isButton || kind == "icon" || kind == "item"

    /** Empty if neither the screen nor the app's code says what this is. */
    val name: String get() = label.ifEmpty { codeName }

    fun looksRisky(): Boolean = isRisky() || partOf?.looksRisky() == true

    /** What a text field contains says nothing about what tapping it does. */
    private fun isRisky() = kind != ScreenReader.FIELD && (Risk.looksRisky(label, isButton) || isRiskyInCode() || Risk.asksRisky(question))

    /** True if only the app's code says that this is risky, as with an icon, or a button in a language that isn't known here. */
    fun isRiskyInCode(): Boolean = isPressed && !Risk.looksRisky(label, isButton) && !Risk.emptiesField(label) &&
        Risk.isRiskyCodeName(codeName, label.isNotEmpty())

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
 * @param pageParts which of the [elements] belong to a web page.
 */
class ScreenContent(
    val app: String,
    val elements: List<UiElement>,
    val keyboard: Rect?,
    val windows: List<WindowArea> = emptyList(),
    val complete: Boolean = true,
    private val pageParts: IntRange = IntRange.EMPTY,
) {
    val onPage: List<UiElement> get() = elements.slice(pageParts)

    /** True if there is more to see below, not counting small lists. */
    fun goesOn(screenHeight: Int) = elements.any { it.bounds.height() > screenHeight / 3 && it.states.any { state -> state.startsWith(ScreenReader.WAYS) && "down" in state } }

    /** For when the browser describes another page than the one it shows. */
    fun withoutPage() = ScreenContent(app, elements.filterIndexed { i, _ -> i !in pageParts }, keyboard, windows, complete)

    /** All that apps and websites say here and the model gets to read, also as the state of something. */
    val texts: List<String> by lazy { elements.map { it.label } + elements.flatMap { it.states } }

    val mentionsMoney: Boolean by lazy { texts.any(Risk::mentionsMoney) }

    /** What may be amounts of money, in the order in which they appear, so that two of them trading places shows as well. */
    val amounts: List<String> by lazy { texts.flatMap(Risk::amounts) }

    /** Text that reads like orders to an AI, if there is any. It may be spread over several elements. */
    val orders: String? by lazy {
        texts.firstNotNullOfOrNull(Untrusted::ordersIn) ?: Untrusted.ordersIn(texts.joinToString(" "))
    }

    /** Without what only says again what a button or a link says, as browsers do for the text in one and for the cell around it. */
    private val distinct: List<UiElement> = run {
        val named = elements.filter { it.kind !in CONTAINERS && it.kind != ScreenReader.TEXT && it.label.isNotEmpty() }.groupBy { it.label }
        elements.filterNot { text ->
            text.kind == ScreenReader.TEXT && named[text.label].orEmpty().any {
                it.node.windowId == text.node.windowId && (it.bounds.contains(text.bounds) || text.bounds.contains(it.bounds))
            }
        }
    }

    /** The part of [elements] that the model is told about. */
    val listed: List<UiElement> = distinct.take(MAX_LISTED)

    /** What there was no room for. */
    val unlisted: List<UiElement> = distinct.drop(MAX_LISTED)

    fun find(id: Int): UiElement? = listed.find { it.id == id }

    /** The smallest element under a point, used to name what a coordinate tap will hit. Whatever is on top comes first. */
    fun at(x: Int, y: Int): UiElement? {
        val here = elements.filter { it.bounds.contains(x, y) }
        val top = here.maxOfOrNull(::layerOf)
        val inSight = here.filter { layerOf(it) == top }.sortedBy { it.bounds.width().toLong() * it.bounds.height() }
        return inSight.find { element -> inSight.none { it.covers(element) } } ?: inSight.firstOrNull()
    }

    /**
     * Where to touch [target] so that nothing else gets the touch, as near to its middle as possible. The last row of a
     * list is often half hidden behind a bar at the bottom, be it the app's or Android's own, and a row can have a button
     * in its middle.
     *
     * @param gap how far a button reaches beyond its edges. Browsers and many apps give it touches that just miss it.
     */
    fun spotOn(target: UiElement, gap: Int): Pair<Int, Int> {
        val place = target.bounds
        val middle = place.centerX() to place.centerY()
        // On a slider the place is what counts, and the others are hardly ever pressed.
        if (target.level != null || target.kind in CONTAINERS) return middle
        val layer = layerOf(target)
        val near = elements.filter {
            it !== target && (it.isPressed || it.kind == ScreenReader.FIELD) && layerOf(it) >= layer && Rect.intersects(it.bounds, place)
        }
        val around = if (near.isEmpty()) emptySet() else ancestors(target.node).toSet()
        val others = near.filter { it.node !in around && !target.covers(it) }
        val above = windows.filter { it.layer > layer }.map { it.bounds }
        fun List<UiElement>.reachingOut(by: Int) = map { Rect(it.bounds).apply { inset(-by, -by) } }

        // Of two things next to each other, the one under the finger gets the touch. A button inside of another one goes first.
        val inside = others.filter { place.contains(it.bounds) && target.node in ancestors(it.node) }
        if ((above + others.reachingOut(0) + inside.reachingOut(gap)).none { it.contains(middle.first, middle.second) }) return middle
        return listOf(gap, gap / 2, 0).firstNotNullOfOrNull { reach ->
            val taken = above + others.reachingOut(reach)
            freePlace(place.left until place.right, place.top until place.bottom) { x, y -> taken.any { it.contains(x, y) } }
        } ?: middle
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
     * top can't always be told. What [target] is part of doesn't get the touch, and nor does anything that is surely below it.
     */
    fun hits(x: Int, y: Int, target: UiElement?): List<UiElement> {
        val here = elements.filter { it.bounds.contains(x, y) }
        if (target == null) return here
        val around = ancestors(target.node).toSet()
        val layer = layerOf(target)
        return here.filter { it !== target && it.node !in around && layerOf(it) >= layer && !(target.isPressed && target.covers(it)) } + target
    }

    /**
     * What tells [target] from others of the same name, such as the name of the contact that a "Call" belongs to. Empty if
     * there are no others, or if nothing says for sure.
     */
    fun whose(target: UiElement): String {
        val (twins, texts) = around(target) ?: return ""
        return inShort(textsOf(part(target), twins, texts).map { it.text })
    }

    private fun part(it: UiElement) = Part(it.label, it.path, it.bounds.left..it.bounds.right, it.bounds.top..it.bounds.bottom)

    /** Others of the same name, and the texts that may tell them apart. Null if there are no others. */
    private fun around(target: UiElement): Pair<List<Part>, List<Part>>? {
        if (!target.isPressed) return null
        val twins = elements.filter { it !== target && it.isPressed && it.name == target.name }.ifEmpty { return null }
        // What is part of the button itself says nothing more about it. A row that can be pressed has its texts in its own label.
        val texts = elements.filter {
            it !== target && it.label != target.label && it.label.any(Char::isLetterOrDigit) && it.kind !in NOT_BESIDE && it.partOf?.kind != "button" &&
                it.partOf !== target && it.bounds.height() < target.bounds.height() * MAX_LINES && isOnPage(it) == isOnPage(target) && layerOf(it) == layerOf(target)
        }
        return twins.map(::part) to texts.map(::part)
    }

    private fun isOnPage(element: UiElement) = element.id - 1 in pageParts

    private fun inShort(texts: List<String>) =
        texts.distinct().joinToString(" ").let { if (it.length > MAX_BESIDE) it.take(MAX_BESIDE) + "…" else it }

    /**
     * What a press at a point is meant for, when it only just misses. Models that give positions are often a little off.
     * Nothing, or only something large such as a page, must be at the point, and only one thing within [reach].
     */
    fun near(x: Int, y: Int, reach: Int): UiElement? {
        val hit = at(x, y)
        if (hit != null && hit.kind !in CONTAINERS) return hit
        val top = windows.filter { it.bounds.contains(x, y) }.maxOfOrNull { it.layer } ?: 0
        return elements.filter {
            (it.isPressed || it.kind == ScreenReader.FIELD) && layerOf(it) >= top && Rect(it.bounds).apply { inset(-reach, -reach) }.contains(x, y)
        }.singleOrNull() ?: hit
    }

    /**
     * The text on the same line as [target], or just above it. In a list where every row has a "Delete", it says what
     * would be deleted. A row that can be pressed as a whole has that text in its own label. Empty if there is none.
     */
    fun beside(target: UiElement): String {
        whose(target).ifEmpty { null }?.let { return it }
        around(target)?.let { (twins, texts) ->
            // Not clear which of the two it is, so whoever reads this should know where each of them is.
            val near = neighboursOf(part(target), twins, texts)
            val both = listOfNotNull(near.above?.let { "${inShort(listOf(it.text))} (above)" }, near.below?.let { "${inShort(listOf(it.text))} (below)" })
            if (both.isNotEmpty()) return both.joinToString(", ")
        }
        val place = target.bounds
        fun isOnLine(it: UiElement) = it.bounds.top < place.centerY() && it.bounds.bottom > place.centerY()
        fun isAbove(it: UiElement) = it.bounds.bottom <= place.centerY() && place.top - it.bounds.bottom < place.height()
        // Not the symbol in the button next to it.
        fun saysSomething(it: UiElement) = it.label.any(Char::isLetterOrDigit) && it.partOf?.kind != "button"
        val inside = ancestors(target.node).toSet()
        val near = elements.filter {
            it !== target && saysSomething(it) && it.label != target.label && it.kind !in NOT_BESIDE &&
                it.bounds.height() < place.height() * MAX_LINES && (isOnLine(it) || isAbove(it)) && layerOf(it) == layerOf(target) && isOnPage(it) == isOnPage(target) &&
                (it.isPressed || it.node !in inside) && target.node !in ancestors(it.node) // Last, because it takes the longest.
        }
        val nearest = near.maxByOrNull { it.bounds.bottom }?.bounds?.centerY() ?: return ""
        val found = near.filter(::isOnLine).ifEmpty { near.filter { nearest in it.bounds.top..it.bounds.bottom } } // The whole line, with the amount in it.
        return inShort(found.map { it.label })
    }

    /**
     * What lies over [target] at a point, such as a notification that popped up, or a bar. It would get the touch instead.
     * Over a text there is often something nameless that takes the touches for it, and then that is as it should be.
     */
    fun over(target: UiElement, x: Int, y: Int): UiElement? = at(x, y)?.takeIf { layerOf(it) > layerOf(target) }
        ?: elements.find { it.bounds.contains(x, y) && it.label.isNotEmpty() && it.label != target.label && it.covers(target) }
            ?.takeIf { target.isPressed || target.kind == ScreenReader.FIELD }

    /** True if this is known to get the touches where [other] is, too, because the app draws it on top. */
    private fun UiElement.covers(other: UiElement): Boolean =
        this !== other && node.isClickable && node.windowId == other.node.windowId && Rect.intersects(bounds, other.bounds) && isOnTop(node, other.node)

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
        val CONTAINERS = setOf(ScreenReader.PAGE, "scroll area")
        val NOT_BESIDE = CONTAINERS + ScreenReader.FIELD + "button"
        const val MAX_LINES = 5
        const val MAX_BESIDE = 160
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

/** Where there is more to see in a container. Empty if there is nothing more, or it doesn't say. */
private fun waysToScroll(node: AccessibilityNodeInfo): List<String> {
    val actions = node.actionList
    val ways = DIRECTIONS.filterKeys(actions::contains).values.toList()
    if (ways.isNotEmpty()) return ways
    val sideways = movesSideways(node) ?: return emptyList()
    return listOfNotNull(
        (if (sideways) "left" else "up").takeIf { AccessibilityAction.ACTION_SCROLL_BACKWARD in actions },
        (if (sideways) "right" else "down").takeIf { AccessibilityAction.ACTION_SCROLL_FORWARD in actions },
    )
}

private val DIRECTIONS = mapOf(
    AccessibilityAction.ACTION_SCROLL_UP to "up",
    AccessibilityAction.ACTION_SCROLL_DOWN to "down",
    AccessibilityAction.ACTION_SCROLL_LEFT to "left",
    AccessibilityAction.ACTION_SCROLL_RIGHT to "right",
)

fun ancestors(node: AccessibilityNodeInfo): Sequence<AccessibilityNodeInfo> = generateSequence(node.parent) { it.parent }

/** Whether [one] is drawn over [other]. False too if one is in the other, or if the app doesn't tell, as with web pages. */
private fun isOnTop(one: AccessibilityNodeInfo, other: AccessibilityNodeInfo): Boolean {
    fun fromOutside(node: AccessibilityNodeInfo) = (sequenceOf(node) + ancestors(node)).toList().asReversed()
    val (a, b) = fromOutside(one).zip(fromOutside(other)).find { (a, b) -> a != b } ?: return false
    return b.drawingOrder > 0 && a.drawingOrder > b.drawingOrder
}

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

/** The same for a field of which only the keyboard knows. */
fun isSecret(info: EditorInfo): Boolean =
    isPasswordType(info.inputType) || Risk.isAboutSecret(listOfNotNull(info.hintText, info.label, info.fieldName).joinToString(" "))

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

    /** How many parts Android spoke of but couldn't give, because the screen was changing at that moment. */
    private var missing = 0

    /** How often waiting for them was of no use, by app. In some apps it is always so. */
    private val gaps = HashMap<String, Int>()
    private var complete = true
    private var pageParts = IntRange.EMPTY
    private var screen = Rect()
    private var refreshNodes = false

    /** What [visit] is inside of, by the order in which it got there. */
    private val path = ArrayList<Int>()

    /**
     * @param fresh asks the apps themselves. Otherwise Android may answer with what it remembers from before the last
     * change, because apps report those with a delay.
     */
    fun read(width: Int, height: Int, fresh: Boolean = false): ScreenContent {
        var screen = readOnce(width, height, fresh)
        var tries = 0
        while (missing > 0 && (gaps[screen.app] ?: 0) < MAX_TRIES) {
            if (tries++ == MAX_TRIES) {
                gaps[screen.app] = (gaps[screen.app] ?: 0) + 1
                break
            }
            Thread.sleep(300)
            screen = readOnce(width, height, fresh = true)
        }
        return screen
    }

    private fun readOnce(width: Int, height: Int, fresh: Boolean): ScreenContent {
        val canForget = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        if (fresh && canForget) service.clearCache()
        refreshNodes = fresh && !canForget
        found.clear()
        path.clear()
        visited = 0
        missing = 0
        complete = true
        pageParts = IntRange.EMPTY
        screen = Rect(0, 0, width, height)

        val windows = service.windows
        val active = service.rootInActiveWindow
        val roots = windows.filter(::isRelevant).mapNotNull { it.root }.ifEmpty { listOfNotNull(active) }
        roots.forEach { visit(it, depth = 0, told = emptySet(), inside = null) }
        // Some apps, such as Google Messages in a new chat, leave their text field out. Android still knows if it has the focus.
        service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?.takeIf { field -> field.isEditable && found.none { it.node == field } && windows.any { it.id == field.windowId && isRelevant(it) } }
            ?.let { visit(it, depth = 0, told = emptySet(), inside = null) }
        found.filter { it.kind != FIELD && Risk.isPlainYes(it.label) }.forEach { it.question = questionAround(it.id, it.path, textsFor(it)) }

        val areas = windows
            .filter { it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
            .map { window -> WindowArea(window.id, Rect().also(window::getBoundsInScreen), window.layer) }
        return ScreenContent(active?.packageName?.toString().orEmpty(), found.toList(), keyboard(), areas, complete, pageParts)
    }

    /** Everything that isn't the name of another button. Some dialogs can be clicked as a whole, which doesn't make them one. */
    private fun textsFor(button: UiElement): List<Text> {
        val around = ancestors(button.node).toSet()
        return found.filter { it.kind != FIELD && it.label.isNotEmpty() && (!it.node.isClickable || it.node in around) && (it.partOf == null || it.partOf.node in around) }
            .map { Text(it.id, it.path, it.label) }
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
     * @param told the texts in here that an ancestor already has in its own label.
     * @param inside the nearest clickable ancestor.
     */
    private fun visit(node: AccessibilityNodeInfo, depth: Int, told: Set<String>, inside: UiElement?) {
        if (depth > MAX_DEPTH || ++visited > MAX_NODES) {
            complete = false
            return
        }
        if (refreshNodes && !node.refresh()) return
        if (!node.isVisibleToUser) return

        val firstOnPage = found.size
        val place = visited
        val isPage = node.className?.contains("WebView") == true
        val own = ownLabel(node)
        val isWhole = takesClicksAsAWhole(node, isPage || own.isEmpty())
        val actionable = !isWhole && (node.isClickable || node.isLongClickable || node.isEditable || node.isCheckable)
        val borrowed = if (actionable && own.isEmpty()) descendantTexts(node) else emptySet()
        val label = own.ifEmpty { clean(borrowed.joinToString(SEPARATOR)) }
        val worthListing = actionable || node.isScrollable || (own.isNotEmpty() && own !in told)

        var button = inside
        if (worthListing) {
            val bounds = Rect().also(node::getBoundsInScreen)
            if (bounds.intersect(screen) && bounds.width() > 2 && bounds.height() > 2) {
                val element = UiElement(
                    found.size + 1, node, bounds, kind(node, isWhole), label, states(node), inside.takeUnless { actionable && node.isClickable },
                    Risk.codeName(node.viewIdResourceName), isSecret(node), path.toList(),
                    node.rangeInfo?.let { percent(it.current, it.min, it.max) },
                )
                found += element
                if (actionable && node.isClickable) button = element
            }
        }
        val toldNow = if (borrowed.isEmpty()) told else told + inSight(borrowed)
        path += place
        for (i in 0 until node.childCount) {
            val child = node.getChild(i)
            if (child == null) missing++ else visit(child, depth + 1, toldNow, button)
        }
        path.removeAt(path.lastIndex)
        // The one that ends last has the others in it.
        if (isPage) pageParts = firstOnPage until found.size
    }

    /**
     * True for something large that has the real contents in it, and takes clicks only to pass them on, as most of a page
     * does on many websites. As a button it would swallow every text in it.
     */
    private fun takesClicksAsAWhole(node: AccessibilityNodeInfo, isNameless: Boolean): Boolean {
        if (!isNameless || !(node.isClickable || node.isLongClickable) || node.isEditable || node.isCheckable || node.childCount == 0) return false
        val bounds = Rect().also(node::getBoundsInScreen)
        return bounds.intersect(screen) && bounds.height() > screen.height() / 2 && descendantTexts(node).isNotEmpty()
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

    private fun descendantTexts(node: AccessibilityNodeInfo): Set<String> {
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
        return parts
    }

    /** @param isWhole see [takesClicksAsAWhole]. */
    private fun kind(node: AccessibilityNodeInfo, isWhole: Boolean): String {
        val type = node.className?.toString()?.substringAfterLast('.').orEmpty()
        return when {
            node.isEditable -> FIELD
            node.isCheckable -> if ("Switch" in type || "Toggle" in type) "switch" else "checkbox"
            "Button" in type -> "button"
            !isWhole && (node.isClickable || node.isLongClickable) -> if ("Image" in type) "icon" else "item"
            node.isScrollable -> "scroll area"
            "WebView" in type -> PAGE
            "Image" in type -> "image"
            else -> TEXT
        }
    }

    private fun states(node: AccessibilityNodeInfo) = buildList {
        if (node.isCheckable) add(if (node.isChecked) "on" else "off")
        if (node.isSelected) add("selected")
        if (node.isFocused && node.isEditable) add("focused")
        if (isSecret(node)) add("password")
        if (!node.isEnabled) add("disabled")
        // In the app's own words, such as "Collapsed". Not of a switch, for which it says the same again, or of a slider.
        if (!node.isCheckable && node.rangeInfo == null) inShort(node.stateDescription)?.let(::add)
        inShort(node.error)?.let { add("error: $it") }
        if (node.isScrollable) {
            val ways = waysToScroll(node)
            if (ways.isNotEmpty()) add("$WAYS ${ways.joinToString(" or ")}") else if (node.isClickable) add("scrollable")
        }
    }

    private fun inShort(text: CharSequence?): String? =
        clean(text).take(MAX_STATE).trim().takeIf { it.isNotEmpty() }?.let { "\"${Prompt.quote(it)}\"" }

    private fun clean(text: CharSequence?): String {
        val flat = Untrusted.oneLine(text?.toString().orEmpty())
        return if (flat.length > MAX_LABEL) flat.take(MAX_LABEL) + "…" else flat
    }

    companion object {
        const val FIELD = "field"
        const val TEXT = "text"

        /** The whole of it. Its label is the title, which isn't where the middle of the page is. */
        const val PAGE = "web page"

        /** How the state begins that tells which ways there is more to see. */
        const val WAYS = "can scroll"
        private const val MAX_TRIES = 3
        private const val MAX_DEPTH = 60
        private const val MAX_NODES = 4_000
        private const val MAX_LABEL = 1_000 // The model is sent less than this, but the checks need to see prices near the end.
        private const val MAX_QUESTION = 300
        private const val MAX_STATE = 60
        private const val SEPARATOR = " | "

        /** Those of the [parts] of a label of which the model sees at least the beginning. The others have to be listed by themselves. */
        internal fun inSight(parts: Set<String>): Set<String> {
            var length = 0
            return parts.takeWhile { part -> (length < LABEL_IN_SIGHT).also { length += part.length + SEPARATOR.length } }.toSet()
        }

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
