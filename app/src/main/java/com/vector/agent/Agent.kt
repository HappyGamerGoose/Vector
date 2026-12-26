package com.vector.agent

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import java.io.ByteArrayOutputStream
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.Semaphore
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.hypot

/** Runs one task: look at the screen, ask the model for a step, do it, repeat. */
class Agent(
    private val service: AgentService,
    private val config: Config,
    private val task: String,
) : Thread("agent") {

    class Outcome(val state: RunLog.State, val message: String)

    /** A step that can't be carried out. The message is for the model, which then tries something else. */
    private class StepException(message: String) : Exception(message)

    /** A place to touch, and the element there if it is a known one. */
    private class Spot(val x: Int, val y: Int, val element: UiElement?)

    /** What the owner said yes to: pressing things called [names], on a screen with these [amounts] if it is about money. */
    private class Approval(val names: List<String>, val amounts: List<String>?)

    /** What a screen looks like, for telling whether it has been seen before. */
    private class Look(val words: Int, val picture: IntArray?)

    private val reader = ScreenReader(service)
    private val overlay = service.overlay
    private val history = History()
    private val loops = LoopCheck<Look> { a, b -> a.words == b.words && samePicture(a.picture, b.picture) }

    /** The screen on which the last step was taken. Null if it may have changed for other reasons since. */
    private var previous: Observation? = null
    private var stepsTaken = 0
    private var badReplies = 0
    private var failures = 0

    /** When the last step began, in the clock that [AgentService.waitUntilSettled] uses. */
    private var actedAt = 0L

    /** Addresses the owner let the agent type, so that pressing enter afterwards doesn't ask again. */
    private val approvedAddresses = HashSet<String>()

    @Volatile private var stopped: Outcome? = null

    /** Safe to call from any thread, and more than once. */
    fun cancel(why: Outcome) {
        if (stopped != null || !isAlive) return
        stopped = why
        interrupt()
    }

    /** For when the phone gets locked. Whatever is going on is broken off, and [waitForOwner] takes over. */
    fun pause() {
        if (stopped == null && isAlive) interrupt()
    }

    fun uses(other: Config?): Boolean = other != null && config.isSameAs(other)

    override fun run() {
        ONE_AT_A_TIME.acquireUninterruptibly() // Otherwise the last words of a run that is winding down would land on this one's card.
        try {
            runTask()
        } finally {
            ONE_AT_A_TIME.release()
        }
    }

    private fun runTask() {
        if (stopped != null) return
        RunLog.start(task)
        overlay.status("Starting", task)
        val outcome = try {
            work()
        } catch (e: ApiException) {
            stopped ?: Outcome(RunLog.State.FAILED, e.message.orEmpty())
        } catch (_: InterruptedException) {
            stopped ?: STOPPED
        } catch (e: Throwable) { // Running out of memory or stack ends the task too, but shouldn't end the app.
            stopped ?: Outcome(RunLog.State.FAILED, "Something went wrong in the app: $e")
        }
        RunLog.finish(outcome.state, outcome.message)
        when (outcome.state) {
            RunLog.State.DONE -> overlay.finish("Done", outcome.message)
            RunLog.State.FAILED -> overlay.finish("Couldn’t finish", outcome.message, failed = true)
            else -> overlay.dismiss()
        }
        service.taskEnded(this)
    }

    /** Goes on for as long as it takes. Only the model or the owner ends a task that is under way. */
    private fun work(): Outcome {
        var started = false
        while (true) {
            try {
                if (!started) service.goHome()
                started = true
                step()?.let { return it }
            } catch (e: InterruptedException) {
                if (stopped != null) throw e
                waitForOwner()
            }
        }
    }

    /**
     * While the phone is locked nothing is looked at, sent or touched. Afterwards the owner has to say that the task may
     * go on, because by then they may be using the phone for something else.
     */
    private fun waitForOwner() {
        previous = null
        while (true) {
            try {
                while (service.isLocked()) sleep(500)
                service.phoneUnlocked(this)
                overlay.ask("Paused", "The phone was locked, so this task waited. Tap Continue to go on with it.\n\n$task", yes = "Continue")
                break
            } catch (e: InterruptedException) { // Locked again, or stopped.
                if (stopped != null) throw e
            }
        }
        history.add(Turn("(paused)", "Paused", "The phone was locked for a while. The screen may be a different one now."))
    }

    /** One look and one step. Null when the task goes on. */
    private fun step(): Outcome? {
        service.waitUntilSettled(actedAt)
        if (service.isLocked()) throw InterruptedException()
        if (service.ownAppInFront()) {
            leaveOwnApp()
            return null
        }
        if (service.screenIsHidden()) {
            leaveToOwner(
                "Vector can’t see this screen",
                "Android hides it, or it is still loading. If it asks you something, answer it yourself, then tap Continue.",
            )
            return null
        }
        val seen = observe() ?: return null
        previous?.let { if (unchanged(it, seen)) history.last?.addNote("The screen looks the same as before.") }
        previous = seen

        overlay.status("Step ${stepsTaken + 1}", "Thinking")
        val reply = nextReply(seen) ?: return null
        stopped?.let { return it }
        if (service.isLocked()) throw InterruptedException()

        val action = try {
            AgentAction.parse(reply)
        } catch (e: BadReplyException) {
            return notUnderstood(reply.trim(), e.message.orEmpty())
        }
        badReplies = 0
        history.takeNotes(action.notes)

        when (action.name) {
            "done" -> return Outcome(RunLog.State.DONE, action.text("message").ifEmpty { "Finished." })
            "fail" -> return Outcome(RunLog.State.FAILED, action.text("message").ifEmpty { "The model gave up." })
        }
        val description = describe(action, seen)
        val summary = "$description. ${action.thought.take(MAX_SUMMARY)}"
        val times = timesTaken(action, seen)
        if (times >= STUCK) {
            loops.clear()
            askForAdvice(description, times)?.let {
                history.add(Turn(action.toJson(), summary, "Not done again, because it kept leading back here. $it", keep = true))
                return null
            }
        }
        stepsTaken++
        overlay.status("Step $stepsTaken: $description", action.thought)
        val result = try {
            perform(action, description, seen)
        } catch (e: InterruptedException) {
            if (stopped == null) record(action, description, summary, "The phone was locked during this step, so it may or may not have happened.")
            throw e
        }
        val warning = if (times < REPEATING) "" else
            " You have now done this $times times on this same screen. If it isn't getting you further, try something else."
        record(action, description, summary, result + warning)
        return null
    }

    private fun record(action: AgentAction, description: String, summary: String, result: String) {
        history.add(Turn(action.toJson(), summary, result, keep = action.name == "ask" || REFUSED in result))
        RunLog.add(RunLog.Entry(description, action.thought, result))
    }

    private fun notUnderstood(reply: String, why: String): Outcome? {
        history.add(Turn(reply.take(300), "(unusable reply)", "Not understood: $why Reply with only the JSON object."))
        if (++badReplies < MAX_BAD_REPLIES) return null
        val problem = "The model didn’t answer in the format this app needs."
        if (stepsTaken == 0) {
            return Outcome(RunLog.State.FAILED, "$problem A stronger vision model may work. It said: ${reply.take(200)}")
        }
        badReplies = 0
        overlay.ask("The model lost its way", "$problem It said: ${reply.take(200)}\n\n$TRY_AGAIN", yes = "Continue")
        return null
    }

    /**
     * The model's reply to what is on screen. Null when there is none, and time has passed, so the screen has to be looked
     * at afresh. A task that is under way outlasts trouble with the connection or the server.
     */
    private fun nextReply(seen: Observation): String? = try {
        askModel(Prompt.user(task, history, seen, config.coords), seen.jpeg).also { failures = 0 }
    } catch (e: ApiException) {
        previous = null
        if (!e.tooLong || !history.shrink()) {
            if (stepsTaken == 0) throw e // Nothing is lost by ending here, and most likely something in Settings is wrong.
            if (e.temporary && ++failures < MAX_FAILURES) {
                overlay.status("Waiting for the model", "${e.message} Vector keeps trying.")
                sleep(RETRY_MS)
            } else {
                failures = 0
                overlay.ask("The model isn’t answering", "${e.message}\n\n$TRY_AGAIN", yes = "Continue")
            }
        }
        null
    }

    /** Waits on another thread's request, because connecting can't be interrupted and Stop has to work at once. */
    private fun askModel(prompt: String, jpeg: ByteArray?): String {
        val client = VlmClient(config)
        val reply = CompletableFuture<String>()
        thread(name = "request") {
            try {
                reply.complete(client.complete(Prompt.system(config.coords), prompt, jpeg))
            } catch (e: Throwable) {
                reply.completeExceptionally(e)
            }
        }
        return try {
            reply.get()
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        } catch (e: InterruptedException) {
            client.cancel() // Or it would go on sending what was on screen, however long ago that was.
            throw e
        }
    }

    /** How often this step was taken on this screen lately. Asking the owner something doesn't count. */
    private fun timesTaken(action: AgentAction, seen: Observation): Int {
        if (action.name == "ask" || action.name == "handoff") return 1
        val words = seen.content.elements.map { it.label.replace(CLOCK, "") to it.states }
        val step = "${action.essence()} on ${targetOf(action, seen)?.label}"
        return loops.count(Look(words.hashCode(), seen.thumbnail), step, isWait = action.name == "wait")
    }

    /** Null when the owner has none, and the task should carry on as it was. */
    private fun askForAdvice(description: String, times: Int): String? {
        val question = "It has tried this $times times on the same screen: $description.\n\n" +
            "Tell it what to do instead, or leave this empty to let it carry on. $NO_SECRETS"
        val reply = overlay.ask("Is Vector stuck?", question, yes = "Continue", wantsText = true).text.trim()
        return if (reply.isEmpty()) null else ownersWords(reply)
    }

    private fun ownersWords(reply: String) = when {
        reply.isBlank() -> "The owner sent an empty answer."
        Risk.hasCardNumber(reply) -> "The answer had a card number in it, so it was not passed on. Use \"handoff\" for those."
        else -> "The owner answered: \"$reply\"."
    }

    /** The model must not be able to change its own safeguards, or where the screen is sent. */
    private fun leaveOwnApp() {
        overlay.ask(
            "Paused",
            "Vector doesn’t work on its own screens. Tap Continue to go on with the task, or Stop to end it.",
            yes = "Continue",
        )
        service.goHome()
        history.add(Turn("(Vector's own screen)", "Left Vector's own screen", "This app's own screens are off limits. You are back on the home screen."))
    }

    /** For screens that can't be seen. Nothing about them is sent to the model. */
    private fun leaveToOwner(title: String, why: String) {
        overlay.ask(title, "$why $DRAG_HINT", yes = "Continue")
        history.add(Turn("(protected screen)", "Protected screen", "The owner handled a screen you couldn't see."))
    }

    // --- Looking ---

    /** Null when this screen isn't for the model, or the owner had to step in. It then has to be looked at afresh. */
    private fun observe(): Observation? {
        var looks = 0
        var suspicious = false
        while (true) {
            val bitmap = service.screenshot()
            val seen = describeScreen(bitmap)
            // Any of these can have come up since the last check, and then nothing about the screen may be sent.
            if (service.isLocked() || service.ownAppInFront() || service.screenIsHidden()) return null
            // Apps such as banks mark their windows secure, and Android blanks them out of screenshots.
            if (service.hasSecureWindow() || (bitmap != null && isBlankedOut(bitmap, seen.content))) {
                if (suspicious) {
                    leaveToOwner(
                        "This screen is protected",
                        "The app doesn’t allow screenshots, so Vector can’t see it. Do this step yourself, then tap Continue.",
                    )
                    return null
                }
                suspicious = true
                sleep(1_500) // Often just an app starting up.
                continue
            }
            // No app at all means one is still opening. An app without labels may simply draw everything itself, as games do.
            val patience = if (seen.content.app.isEmpty()) 5 else 1
            if (seen.content.elements.any { it.label.isNotEmpty() } || looks++ >= patience) return seen
            service.waitUntilSettled()
        }
    }

    private fun describeScreen(bitmap: Bitmap?): Observation {
        val metrics = service.resources.displayMetrics
        val width = bitmap?.width ?: metrics.widthPixels
        val height = bitmap?.height ?: metrics.heightPixels
        val (imageWidth, imageHeight) = ImageFit.size(width, height)
        val content = reader.read(width, height)
        val image = bitmap?.let { coverPasswords(Bitmap.createScaledBitmap(it, imageWidth, imageHeight, true), content, width, height) }
        val jpeg = image?.let {
            ByteArrayOutputStream().apply { it.compress(Bitmap.CompressFormat.JPEG, 80, this) }.toByteArray()
        }
        val thumbnail = image?.let {
            IntArray(THUMB * THUMB).also { out ->
                Bitmap.createScaledBitmap(it, THUMB, THUMB, true).getPixels(out, 0, THUMB, 0, 0, THUMB, THUMB)
            }
        }
        return Observation(content, width, height, imageWidth, imageHeight, jpeg, thumbnail)
    }

    /** Paints over password fields, whose last character Android shows for a moment, before the picture leaves the phone. */
    private fun coverPasswords(image: Bitmap, content: ScreenContent, width: Int, height: Int): Bitmap {
        val fields = content.elements.filter { it.node.isPassword }
        if (fields.isEmpty()) return image
        val covered = image.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(covered)
        canvas.scale(covered.width / width.toFloat(), covered.height / height.toFloat())
        val paint = Paint().apply { color = Color.GRAY }
        fields.forEach { canvas.drawRect(it.bounds, paint) }
        return covered
    }

    /**
     * True when the picture is pure black, or is in one of the windows where Android says there is text. The second also
     * works when only part of the screen is protected, or something such as the volume control floats over it.
     */
    private fun isBlankedOut(bitmap: Bitmap, content: ScreenContent): Boolean {
        val top = bitmap.height / 10 // Below the status bar, and above the navigation bar or keyboard.
        val bottom = minOf(bitmap.height * 9 / 10, content.keyboard?.top ?: bitmap.height)
        if (isBlack(bitmap, Rect(0, top, bitmap.width, bottom))) return true
        return content.elements
            .filter { it.label.isNotEmpty() && content.keyboard?.let { keys -> Rect.intersects(keys, it.bounds) } != true }
            .groupBy { it.node.windowId }
            .any { (_, elements) ->
                val black = elements.count { isBlack(bitmap, it.bounds) }
                black >= 2 && black * 2 >= elements.size
            }
    }

    private fun isBlack(bitmap: Bitmap, area: Rect): Boolean {
        val part = Rect(0, 0, bitmap.width, bitmap.height)
        if (!part.intersect(area)) return false
        val row = IntArray(part.width())
        for (y in part.top until part.bottom step 4) {
            bitmap.getPixels(row, 0, row.size, part.left, y, row.size, 1)
            if (row.any { it and 0xFFFFFF != 0 }) return false
        }
        return true
    }

    private fun unchanged(before: Observation, now: Observation): Boolean {
        fun summary(seen: Observation) = seen.content.elements.map { Triple(it.label, it.bounds, it.states) }
        if (summary(before) != summary(now)) return false
        return samePicture(before.thumbnail, now.thumbnail)
    }

    private fun samePicture(a: IntArray?, b: IntArray?): Boolean {
        if (a == null || b == null) return true
        val difference = a.indices.sumOf { abs(Color.luminance(a[it]) - Color.luminance(b[it])).toDouble() } / a.size
        return difference < 0.005
    }

    private fun Turn.addNote(note: String) {
        result = "$result $note"
    }

    // --- Doing ---

    /** Carries out a step and returns what to tell the model about it. */
    private fun perform(action: AgentAction, description: String, seen: Observation): String = try {
        attempt(action, description, seen)
    } catch (e: StepException) {
        e.message.orEmpty()
    }

    private fun attempt(action: AgentAction, description: String, seen: Observation): String {
        val target = targetOf(action, seen)
        action.element?.let {
            if (target == null && action.name in TARGETED) throw StepException("There is no element $it on this screen.")
        }
        val url = action.webAddress()
        if (action.name == "open_url" && url == null) return "Give a full web address, such as https://example.com."

        val app = target?.node?.packageName?.toString() ?: seen.content.app
        val handsOn = action.name in HANDS_ON
        if (handsOn && (Risk.isOwnerOnly(app) || service.isOwnersScreen())) return handOff(OWNERS_PROMPT)
        whyNot(action, target, seen)?.let { return it } // Before bothering the owner with it.
        val risks = risksOf(action, target, seen)
        val approval = if (needsApproval(action, target, seen, url, risks)) {
            if (!approve(description, factsAbout(action, target, seen, url, risks), action.thought)) return REFUSED
            if (handsOn && service.isOwnersScreen()) return handOff(OWNERS_PROMPT)
            val names = risks.map { it.riskyLabel() } + listOfNotNull(target?.label)
            Approval(names, seen.content.amounts.takeIf { seen.content.mentionsMoney || names.any(Risk::isSpending) })
        } else {
            null
        }
        actedAt = SystemClock.uptimeMillis()
        return when (action.name) {
            "open_app" -> service.openApp(action.text("name")) ?: "Opened."
            "open_url" -> service.openUrl(url.orEmpty()) ?: "Opened."
            "tap" -> press(findSpot(action, target, seen, approval), action, holdMs = 60)
            "long_press" -> press(findSpot(action, target, seen, approval), action, holdMs = 800)
            "type" -> type(action, target, seen, approval)
            "scroll" -> scroll(action, target, seen)
            "swipe" -> swipe(action, seen, approval)
            "back" -> global(AccessibilityService.GLOBAL_ACTION_BACK)
            "home" -> global(AccessibilityService.GLOBAL_ACTION_HOME)
            "recents" -> global(AccessibilityService.GLOBAL_ACTION_RECENTS)
            "notifications" -> global(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
            "quick_settings" -> global(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS)
            "wait" -> {
                sleep(((action.number("seconds") ?: 2.0).coerceIn(0.5, MAX_WAIT_S) * 1000).toLong())
                "Waited."
            }
            "ask" -> {
                ownersWords(overlay.ask("Question", "${action.text("question")}\n\n$NO_SECRETS", yes = "Send", wantsText = true).text)
            }
            "handoff" -> handOff(action.text("reason").ifEmpty { action.thought })
            else -> error("Unhandled action ${action.name}")
        }
    }

    /** Steps that would press something they aren't meant to. */
    private fun whyNot(action: AgentAction, target: UiElement?, seen: Observation): String? {
        if (action.name == "type" && target != null && target.field == null) {
            return "That isn't a text field. Tap it if it opens one, then type without \"element\"."
        }
        if (action.name == "swipe") {
            val (x1, y1) = action.point("x1", "y1")?.let { Prompt.toScreen(it, seen, config.coords) } ?: return null
            val (x2, y2) = action.point("x2", "y2")?.let { Prompt.toScreen(it, seen, config.coords) } ?: return null
            // Android takes a very short one for a tap.
            val shortest = MIN_SWIPE_DP * service.resources.displayMetrics.density
            if (hypot((x2 - x1).toFloat(), (y2 - y1).toFloat()) < shortest) return "That is too short for a swipe. Use \"tap\" to press something."
        }
        return null
    }

    /** True for anything the owner has to approve before it is pressed. */
    private fun mustAskAbout(element: UiElement) = element.changesSecurity() || (config.confirmRisky && element.looksRisky())

    /** Whatever a step might press that needs the owner's approval, going by the screen that the model saw. */
    private fun risksOf(action: AgentAction, target: UiElement?, seen: Observation): List<UiElement> {
        val (x, y) = when {
            action.name == "swipe" -> action.point("x1", "y1")?.let { Prompt.toScreen(it, seen, config.coords) }
            action.name !in PRESSES -> null
            action.name == "type" && target?.node?.isFocused == true -> null // Then there is no need to touch it.
            action.element != null -> target?.bounds?.let { it.centerX() to it.centerY() }
            else -> action.point()?.let { Prompt.toScreen(it, seen, config.coords) }
        } ?: return emptyList()
        val hits = seen.content.hits(x, y, target ?: seen.content.at(x, y))
        return hits.filter { mustAskAbout(it) && (action.name != "swipe" || pressesOrSlides(action, it, seen)) }
    }

    /** A swipe that leaves a button doesn't press it, but one that stays inside does. Others are "slide to pay". */
    private fun pressesOrSlides(action: AgentAction, element: UiElement, seen: Observation): Boolean {
        val (x1, y1) = action.point("x1", "y1")?.let { Prompt.toScreen(it, seen, config.coords) } ?: return false
        val (x2, y2) = action.point("x2", "y2")?.let { Prompt.toScreen(it, seen, config.coords) } ?: return false
        return element.bounds.contains(x2, y2) || abs(x2 - x1) > abs(y2 - y1)
    }

    private fun needsApproval(action: AgentAction, target: UiElement?, seen: Observation, url: String?, risks: List<UiElement>): Boolean {
        if (risks.isNotEmpty()) return true
        return config.confirmRisky && when {
            action.risky -> true
            action.name == "open_url" -> Risk.isUnexpectedSite(url.orEmpty(), task)
            // On a screen with too much on it to read, there is no telling what is there.
            action.name in PRESSES && action.element == null && action.point() != null -> target == null && !seen.content.complete
            action.name == "swipe" -> swipedRow(action, seen, seen.content) != null
            else -> false
        }
    }

    /** What a swipe step would push sideways out of a list, if anything. */
    private fun swipedRow(action: AgentAction, seen: Observation, screen: ScreenContent): UiElement? {
        val (x1, y1) = action.point("x1", "y1")?.let { Prompt.toScreen(it, seen, config.coords) } ?: return null
        val (x2, y2) = action.point("x2", "y2")?.let { Prompt.toScreen(it, seen, config.coords) } ?: return null
        return if (abs(x2 - x1) > abs(y2 - y1)) screen.listRow(x1, y1) else null
    }

    private fun approve(description: String, facts: String, thought: String): Boolean {
        // What the app knows comes first. The model may have been fooled, and then its reasons are wrong too.
        val reason = if (thought.isEmpty()) "" else "The model’s reason: $thought"
        val detail = listOf(facts, reason).filter { it.isNotEmpty() }.joinToString("\n\n")
        val accepted = overlay.ask("$description?", detail, yes = "Allow", no = "Don’t allow").accepted
        if (accepted) sleep(300)
        if (service.isLocked()) throw InterruptedException()
        return accepted
    }

    /** What the title of an approval has no room for. The owner should see all of what they approve. */
    private fun factsAbout(action: AgentAction, target: UiElement?, seen: Observation, url: String?, risks: List<UiElement>): String {
        val others = risks.map { it.riskyLabel() }.distinct() - target?.label.orEmpty()
        val row = if (action.name == "swipe") swipedRow(action, seen, seen.content) else null
        return listOfNotNull(
            url?.takeIf { action.name == "open_url" },
            "“${action.text("text")}”".takeIf { action.name == "type" },
            target?.label?.takeIf { it.length > SHORT_LABEL && action.name != "type" }?.let { "“$it”" },
            if (others.isEmpty()) null else "This may press ${others.joinToString { "“$it”" }}.",
            row?.let { "“${it.label}” $ROW_WARNING" },
        ).joinToString("\n\n")
    }

    private fun handOff(reason: String): String {
        overlay.ask("Your turn", "$reason\nTap Continue when you’ve done it. $DRAG_HINT", yes = "Continue")
        return "The owner did this step and gave control back."
    }

    private fun freshScreen(seen: Observation) = reader.read(seen.screenWidth, seen.screenHeight, fresh = true)

    /**
     * Finds [element] as it is now. The screen can move while the model thinks or the owner decides, and touching where
     * something used to be would press its neighbour. Null when it has gone, or has turned into something risky.
     */
    private fun locate(element: UiElement, screen: ScreenContent): UiElement? {
        val now = screen.elements
        val same = now.find { it.node == element.node }
        if (same != null && Risk.sameLabel(same.label, element.label)) return same
        val moved = now.filter { element.label.isNotEmpty() && it.kind == element.kind && it.label == element.label }
        if (moved.isNotEmpty()) return moved.singleOrNull()
        if (same == null || same.kind == ScreenReader.FIELD) return same
        // Lists reuse their rows for other content. Elsewhere, a changing label is still the same thing, such as a
        // search bar that cycles through suggestions.
        val inList = ancestors(same.node).any { it.isScrollable }
        return if (inList || same.looksRisky()) null else same
    }

    private fun findSpot(action: AgentAction, target: UiElement?, seen: Observation, approval: Approval?): Spot {
        val now = freshScreen(seen)
        val element = target?.let { locate(it, now) ?: throw StepException(CHANGED) }
        val point = if (action.element != null) null else {
            val given = action.point() ?: throw StepException("Give an \"element\", or both \"x\" and \"y\".")
            Prompt.toScreen(given, seen, config.coords) ?: throw StepException("That point is outside the screen.")
        }
        val (x, y) = point?.takeIf { (x, y) -> element?.bounds?.contains(x, y) != false }
            ?: checkNotNull(element).bounds.let { it.centerX() to it.centerY() }
        checkStillFine(x, y, element, now, seen, approval)
        return Spot(x, y, element)
    }

    /**
     * The last check before a touch. Things move and appear while the model thinks and the owner decides, so what is there
     * now must be what the model chose, and must need no approval that the owner didn't give.
     */
    private fun checkStillFine(x: Int, y: Int, element: UiElement?, now: ScreenContent, seen: Observation, approval: Approval?) {
        if (service.isLocked()) throw InterruptedException()
        if (now.isCovered(x, y, element, seen.content)) throw StepException(CHANGED)
        val unapproved = now.hits(x, y, element ?: now.at(x, y)).filter(::mustAskAbout)
            .any { hit -> approval?.names.orEmpty().none { Risk.isStillApproved(it, hit.riskyLabel()) } }
        if (unapproved) throw StepException(CHANGED)
        if (approval?.amounts != null && approval.amounts != now.amounts) throw StepException(NEW_AMOUNT)
    }

    private fun press(spot: Spot, action: AgentAction, holdMs: Long): String {
        if (reader.keyboard()?.contains(spot.x, spot.y) != true) {
            val done = if (action.name == "long_press") "Pressed and held." else "Tapped."
            return if (service.tap(spot.x, spot.y, holdMs)) done else "Android cancelled the touch."
        }
        // One of the keys may send a message, and nothing says which.
        if (action.element == null) return "Don't tap the keyboard. Use \"type\", with \"submit\" for its enter key, or \"back\" to close it."
        val clicked = action.name != "long_press" && spot.element != null && service.clickNode(spot.element.node)
        return if (clicked) "Tapped." else "The keyboard covers that element. Use \"back\" to close the keyboard first."
    }

    private fun type(action: AgentAction, target: UiElement?, seen: Observation, approval: Approval?): String {
        val text = action.typedText()
        val append = action.flag("append")
        var chosen: UiElement? = null
        if (action.element != null || action.point() != null) {
            val spot = findSpot(action, target, seen, approval)
            chosen = spot.element?.field
            if (chosen?.node?.isFocused != true) {
                press(spot, action, holdMs = 60)
                sleep(700)
            }
        }
        // Tapping a search box often opens a new screen with the real field, so fall back to whatever has focus.
        val field = chosen?.node?.takeIf { it.refresh() && it.isEditable } ?: service.focusedField()
            ?: return "No text field is active. Tap the field first, then type."
        if (field.isPassword) return handOff("This is a password field. Type it yourself: Vector never handles passwords.")
        val whole = (if (append) service.textIn(field) else "") + text
        if (Risk.hasCardNumber(whole)) return handOff("This looks like a card number. Type it yourself: Vector never handles those.")
        if (config.confirmRisky && !mayOpen(whole, field, action.thought)) return REFUSED
        if (!service.typeInto(field, whole, text, append) && !pasteInstead(field, text, append)) return "This field didn't accept the text."
        if (!action.submits()) return "Typed."

        val typed = service.textIn(field)
        if (config.confirmRisky && !action.risky && service.enterMaySend(field)) {
            if (!approve("Send this", "“${typed.ifEmpty { whole }}”", action.thought)) return "Typed, but not sent. $REFUSED"
        }
        if (service.isOwnersScreen()) return handOff(OWNERS_PROMPT)
        if (!field.refresh() || service.textIn(field) != typed) return "Typed, but not submitted. $CHANGED"
        return if (service.submit(field)) "Typed and submitted." else "Typed, but this field has no enter key. Tap the button for it instead."
    }

    /** Typing an address in a browser opens it, so the owner is asked about the same ones as for open_url. */
    private fun mayOpen(text: String, field: AccessibilityNodeInfo, thought: String): Boolean {
        val address = Risk.typedAddress(text) ?: return true
        if (!service.opensAddresses(field, text) || !Risk.isUnexpectedSite(address, task) || address in approvedAddresses) return true
        return approve("Open ${Risk.siteName(address)}", text, thought).also { if (it) approvedAddresses += address }
    }

    /** Some fields on Android 11 and 12 take only pasted text. That is up to the owner, because it costs them what they copied. */
    private fun pasteInstead(field: AccessibilityNodeInfo, text: String, append: Boolean): Boolean {
        val accepted = overlay.ask(
            "Paste the text here?",
            "This field doesn’t accept typing from Vector. Pasting works, but it replaces anything you have copied.",
            yes = "Paste",
            no = "Don’t paste",
        ).accepted
        return accepted && !service.isOwnersScreen() && service.paste(field, text, append)
    }

    private fun scroll(action: AgentAction, target: UiElement?, seen: Observation): String {
        val direction = action.text("direction").lowercase().ifEmpty { "down" }
        if (direction !in setOf("up", "down", "left", "right")) return "\"direction\" must be up, down, left or right."
        val vertical = direction == "up" || direction == "down"
        val element = target?.let { locate(it, freshScreen(seen)) ?: return CHANGED }

        // Swiping over the keyboard would type, so keep above it.
        val visible = Rect(0, 0, seen.screenWidth, reader.keyboard()?.top ?: seen.screenHeight)
        fun length(area: Rect) = if (vertical) area.height() else area.width()
        // The model may name the list or just something in it. Either way, scroll the list, if it is big enough to swipe in.
        val area = generateSequence(element?.node) { it.parent }
            .filter { it.isScrollable }
            .map { node -> Rect().also(node::getBoundsInScreen) }
            .firstOrNull { it.intersect(visible) && length(it) >= length(visible) / 3 }
            ?: visible
        val across = if (area === visible && element != null && !vertical) element.bounds.centerY() else area.centerY()

        // Stay clear of the edges, where Android's own back and home gestures begin.
        fun x(fraction: Double) = (area.left + area.width() * fraction).toInt()
        fun y(fraction: Double) = (area.top + area.height() * fraction).toInt()

        fun pushedRow() = if (vertical) null else {
            freshScreen(seen).listRow(x(if (direction == "right") 0.82 else 0.18), across)
        }
        val row = if (config.confirmRisky) pushedRow() else null
        if (row != null) {
            if (!approve("Swipe sideways here", "“${row.label}” $ROW_WARNING", action.thought)) return REFUSED
            if (service.isOwnersScreen()) return handOff(OWNERS_PROMPT)
            if (pushedRow()?.label != row.label) return CHANGED
        }
        val moved = when (direction) {
            "down" -> service.swipe(x(0.5), y(0.75), x(0.5), y(0.28))
            "up" -> service.swipe(x(0.5), y(0.28), x(0.5), y(0.75))
            "right" -> service.swipe(x(0.82), across, x(0.18), across)
            else -> service.swipe(x(0.18), across, x(0.82), across)
        }
        return if (moved) "Scrolled." else "Android cancelled the scroll."
    }

    private fun swipe(action: AgentAction, seen: Observation, approval: Approval?): String {
        val from = action.point("x1", "y1") ?: return "A swipe needs x1, y1, x2 and y2."
        val to = action.point("x2", "y2") ?: return "A swipe needs x1, y1, x2 and y2."
        val (x1, y1) = Prompt.toScreen(from, seen, config.coords) ?: return "The start is outside the screen."
        val (x2, y2) = Prompt.toScreen(to, seen, config.coords) ?: return "The end is outside the screen."
        if (reader.keyboard()?.contains(x1, y1) == true) return "Don't swipe on the keyboard. Use \"type\", or \"back\" to close it."
        val now = freshScreen(seen)
        if (approval != null) {
            val element = seen.content.at(x1, y1)?.let { locate(it, now) ?: return CHANGED }
            if (element?.bounds?.contains(x1, y1) == false) return CHANGED
            checkStillFine(x1, y1, element, now, seen, approval)
        } else {
            val risky = now.hits(x1, y1, now.at(x1, y1)).any { mustAskAbout(it) && pressesOrSlides(action, it, seen) }
            if (risky || (config.confirmRisky && swipedRow(action, seen, now) != null)) return CHANGED
        }
        return if (service.swipe(x1, y1, x2, y2)) "Swiped." else "Android cancelled the swipe."
    }

    private fun global(action: Int): String =
        if (service.performGlobalAction(action)) "Done." else "Android didn't allow that."

    // --- Describing ---

    private fun targetOf(action: AgentAction, seen: Observation): UiElement? {
        action.element?.let { return seen.content.find(it) }
        val (x, y) = action.point()?.let { Prompt.toScreen(it, seen, config.coords) } ?: return null
        return if (seen.content.keyboard?.contains(x, y) == true) null else seen.content.at(x, y)
    }

    private fun describe(action: AgentAction, seen: Observation): String {
        val label = shorten(targetOf(action, seen)?.label.orEmpty())
        val target = if (label.isEmpty()) "the screen" else "“$label”"
        return when (action.name) {
            "open_app" -> "Open ${action.text("name")}"
            "open_url" -> "Open ${Risk.siteName(action.webAddress() ?: action.text("url"))}"
            "tap" -> "Tap $target"
            "long_press" -> "Press and hold $target"
            "type" -> "Type “${shorten(action.typedText())}”" + if (action.submits()) " and press Enter" else ""
            "scroll" -> "Scroll ${action.text("direction").ifEmpty { "down" }}"
            "swipe" -> if (isSideways(action)) "Swipe sideways" else "Swipe"
            "back" -> "Go back"
            "home" -> "Go to the home screen"
            "recents" -> "Show recent apps"
            "notifications" -> "Open notifications"
            "quick_settings" -> "Open quick settings"
            "wait" -> "Wait"
            "ask" -> "Ask you"
            "handoff" -> "Hand over to you"
            else -> action.name
        }
    }

    private fun isSideways(action: AgentAction): Boolean {
        val (x1, y1) = action.point("x1", "y1") ?: return false
        val (x2, y2) = action.point("x2", "y2") ?: return false
        return abs(x2 - x1) > abs(y2 - y1)
    }

    private fun shorten(text: String) = if (text.length > SHORT_LABEL) text.take(SHORT_LABEL) + "…" else text

    companion object {
        private val ONE_AT_A_TIME = Semaphore(1)
        private const val MAX_BAD_REPLIES = 3

        /** With the client's own tries, about eight minutes. */
        private const val MAX_FAILURES = 9
        private const val RETRY_MS = 30_000L
        private const val MAX_WAIT_S = 300.0

        /** After how many times the same step on the same screen the model is warned, and the owner is asked. */
        private const val REPEATING = 4
        private const val STUCK = 10
        private const val MAX_SUMMARY = 120

        /** A clock that ticks doesn't make it a different screen. */
        private val CLOCK = Regex("\\d{1,2}:\\d{2}(:\\d{2})?")
        private const val THUMB = 32
        private const val SHORT_LABEL = 40
        private const val MIN_SWIPE_DP = 48
        private val PRESSES = setOf("tap", "long_press", "type")
        private val HANDS_ON = PRESSES + "swipe"
        private val TARGETED = PRESSES + "scroll"
        private const val CHANGED = "The screen changed before this step, so nothing was touched. Look again."
        private const val NEW_AMOUNT = "An amount on the screen changed after the owner was asked, so nothing was touched. Look again. " +
            "If it keeps changing, use \"handoff\"."
        private const val ROW_WARNING = "is in a list. Swiping sideways there can archive or delete it."
        private const val OWNERS_PROMPT = "Vector leaves Android’s permission and install prompts to you."
        private const val NO_SECRETS = "The model sees your answer, so don’t give it passwords or codes."
        private const val TRY_AGAIN = "Tap Continue to try again, or Stop to end the task."
        private const val DRAG_HINT = "Drag this card if it’s in the way."
        private const val REFUSED = "The owner said no to this step. Don't try it again; find another way or finish."
        val STOPPED = Outcome(RunLog.State.STOPPED, "You stopped this task.")
        val NEW_SETTINGS = Outcome(RunLog.State.STOPPED, "You changed the settings, so this task stopped. Start it again to use them.")
    }
}
