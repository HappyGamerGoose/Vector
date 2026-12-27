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
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.hypot

/** Runs one task: look at the screen, ask the model for a step, do it, repeat. */
class Agent(
    private val service: AgentService,
    private val config: Config,
    task: String,
) : Thread("agent") {
    /** It may have been pasted from somewhere. */
    private val task = Untrusted.visible(task)

    class Outcome(val state: RunLog.State, val message: String)

    /** A step that can't be carried out. The message is for the model, which then tries something else. */
    private class StepException(message: String) : Exception(message)

    /** A place to touch, and the element there if it is a known one. */
    private class Spot(val x: Int, val y: Int, val element: UiElement?)

    /** What the owner said yes to: pressing these [things], on a screen with these [amounts] if it is about money. */
    private class Approval(val things: List<UiElement>, val amounts: List<String>?) {
        fun covers(now: UiElement) = things.any {
            Risk.isStillApproved(it.name, now.risk.name) && Risk.isSameQuestion(it.question, now.risk.question)
        }
    }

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

    /** Everything the owner said: the task, and their answers. */
    private var ownersWords = this.task

    /** What the owner allowed for the rest of the task: addresses to open, web pages to type on, and apps to press blindly in. */
    private val approvedAddresses = HashSet<String>()
    private val approvedPages = HashSet<String>()
    private val approvedApps = HashSet<String>()

    /** Steps the owner said no to, each on the screen it was for. Asking again and again could wear them down. */
    private val refusedSteps = HashSet<Any>()

    /** What this task has typed itself, which it may also replace. */
    private val ownTexts = HashSet<String>()

    private var sawOrders = false

    @Volatile private var stopped: Outcome? = null
    @Volatile private var finished = false

    val isWorking: Boolean get() = stopped == null && !finished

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
        finished = true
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
        if (seen.content.orders != null) sawOrders = true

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
            "done" -> return Outcome(RunLog.State.DONE, action.text("message").ifEmpty { "Finished." } + if (sawOrders) "\n\n$CHECK_RESULT" else "")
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
        val step = listOf(action.essence(), targetOf(action, seen)?.label, wordsOn(seen))
        val result = try {
            if (step in refusedSteps) REFUSED_BEFORE else perform(action, description, seen)
        } catch (e: InterruptedException) {
            if (stopped == null) record(action, description, summary, "The phone was locked during this step, so it may or may not have happened.")
            throw e
        }
        if (REFUSED in result) refusedSteps += step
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
            try {
                reply.get(SLOW_SECONDS, TimeUnit.SECONDS)
            } catch (_: TimeoutException) {
                overlay.status("Step ${stepsTaken + 1}", "Still waiting for the model’s answer")
                reply.get()
            }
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
        val step = "${action.essence()} on ${targetOf(action, seen)?.label}"
        return loops.count(Look(wordsOn(seen), seen.thumbnail), step, isWait = action.name == "wait")
    }

    /** The same for two screens that say the same. */
    private fun wordsOn(seen: Observation): Int = seen.content.elements.map { it.label.replace(CLOCK, "") to it.states }.hashCode()

    /** Null when the owner has none, and the task should carry on as it was. */
    private fun askForAdvice(description: String, times: Int): String? {
        val question = "It has tried this $times times on the same screen: $description.\n\n" +
            "Tell it what to do instead, or leave this empty to let it carry on. $NO_SECRETS"
        val reply = overlay.ask("Is Vector stuck?", question, yes = "Continue", wantsText = true).text.trim()
        return if (reply.isEmpty()) null else takeAnswer(reply)
    }

    private fun askOwner(question: String): String {
        if (question.isBlank()) return "Not asked. Put what you want to know in \"question\"."
        if (Risk.isAboutSecret(question)) {
            return "Not asked. The owner must never tell you a password, PIN, code or card number. Use \"handoff\" so that they enter it themselves."
        }
        return takeAnswer(overlay.ask("The model asks", "$question\n\n$NO_SECRETS", yes = "Send", wantsText = true).text)
    }

    /** What to tell the model about the owner's [reply]. */
    private fun takeAnswer(reply: String): String {
        if (reply.isBlank()) return "The owner sent an empty answer."
        if (Risk.hasCardNumber(reply)) return "The answer had a card number in it, so it was not passed on. Use \"handoff\" for those."
        ownersWords += "\n$reply"
        refusedSteps.clear() // They may have changed their mind.
        return "The owner answered: \"$reply\"."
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
        val fields = content.elements.filter { it.isSecret }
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

    // --- Doing ---

    /** Carries out a step and returns what to tell the model about it. */
    private fun perform(action: AgentAction, description: String, seen: Observation): String = try {
        attempt(action, description, seen)
    } catch (e: StepException) {
        e.message.orEmpty()
    }

    private fun attempt(action: AgentAction, description: String, seen: Observation): String {
        val target = targetOf(action, seen)
        // Otherwise a step meant for one thing would go to whatever has the focus.
        if (action.hasUnclearElement) throw StepException("\"element\" must be a number from the list.")
        action.element?.let {
            if (target == null && action.name in TARGETED) throw StepException("There is no element $it on this screen.")
        }
        val url = action.webAddress()
        if (action.name == "open_url" && url == null) return "Give a full web address, such as https://example.com."

        val app = target?.node?.packageName?.toString() ?: seen.content.app
        val handsOn = action.name in HANDS_ON
        if (handsOn && (Risk.isOwnerOnly(app) || service.isOwnersScreen())) return handOff(OWNERS_PROMPT)
        whyNot(action, target, seen)?.let { return it } // Before bothering the owner with it.
        if (action.name == "type" && target?.field?.isSecret == true) return handOff(SECRET_FIELD)
        if (action.name == "type" && Risk.hasCardNumber(action.typedText())) return handOff(CARD_NUMBER)
        val risks = risksOf(action, target, seen)
        val doubts = if (config.confirmRisky) doubtsAbout(action, target, seen, url, app) else emptyList()
        val approval = if (risks.isNotEmpty() || doubts.isNotEmpty() || (config.confirmRisky && action.risky)) {
            val facts = listOfNotNull("In ${service.appName(app)}.".takeIf { handsOn && app.isNotEmpty() }) + factsAbout(action, target, url, risks) + doubts
            if (!approve(description, facts.joinToString("\n\n"), action.thought)) return REFUSED
            if (handsOn && service.isOwnersScreen()) return handOff(OWNERS_PROMPT)
            if (action.name == "open_url") approvedAddresses += url.orEmpty()
            if (NOT_DESCRIBED in doubts) approvedApps += app
            val things = risks.map { it.risk } + listOfNotNull(target)
            Approval(things, seen.content.amounts.takeIf { seen.content.mentionsMoney || things.any { Risk.isSpending(it.name) } })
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
            "ask" -> askOwner(action.text("question").trim())
            "handoff" -> handOff("The model asks you to do this step: “${action.text("reason").trim().ifEmpty { action.thought }}”\n\n$OWN_JUDGEMENT")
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

    /** Whatever makes a step one that the owner should see first, although nothing it presses is known to be risky. */
    private fun doubtsAbout(action: AgentAction, target: UiElement?, seen: Observation, url: String?, app: String): List<String> = buildList {
        if (action.name == "open_url" && url !in approvedAddresses && Risk.isUnexpectedSite(url.orEmpty(), ownersWords)) add(NOT_NAMED)
        if (action.name == "swipe") swipedRow(action, seen, seen.content)?.let { add("“${it.label}” $ROW_WARNING") }
        val presses = action.name in PRESSES && (target != null || isInSight(action, seen))
        when {
            !presses -> Unit
            target == null && !seen.content.complete -> add("There is too much on this screen for Vector to check what is there.")
            isUndescribed(target, seen) -> if (app !in approvedApps) add(NOT_DESCRIBED)
            action.name != "type" && isNameless(target) && hasUnsentText(seen.content) -> add("This has no name that Vector could check. It may send what is in the text field.")
        }
        // The model may have fallen for it. Moving around is harmless, but everything else is for the owner to judge.
        val opensOther = action.name == "open_url" && !Risk.isOwnersAddress(url.orEmpty(), ownersWords)
        if (presses || action.name == "type" || opensOther) seen.content.orders?.let { add("Careful: this screen has text that reads like orders to an AI: “$it”. $OWN_JUDGEMENT") }
    }

    /** True for a place that can be touched. Others are turned down later, without bothering the owner. */
    private fun isInSight(action: AgentAction, seen: Observation): Boolean {
        val (x, y) = action.point()?.let { Prompt.toScreen(it, seen, config.coords) } ?: return false
        return seen.content.keyboard?.contains(x, y) != true
    }

    /** True where an app doesn't say what it shows, as games do, or only that there is something large, such as a page or a map. */
    private fun isUndescribed(target: UiElement?, seen: Observation): Boolean {
        if (target == null) return true
        val size = target.bounds.width().toDouble() * target.bounds.height() / (seen.screenWidth.toDouble() * seen.screenHeight)
        return (isNameless(target) && size > 0.12) || (target.kind in NOT_PRESSED && size > 0.33)
    }

    private fun isNameless(target: UiElement?) = target != null && target.name.isEmpty() && target.partOf?.name.isNullOrEmpty() && target.kind != ScreenReader.FIELD

    /** Not counting searches and addresses. */
    private fun hasUnsentText(screen: ScreenContent) = screen.elements.any {
        it.kind == ScreenReader.FIELD && !it.isSecret && service.textIn(it.node).isNotBlank() &&
            !Risk.isSearchField(fieldName(it.node)) && Risk.typedAddress(it.label) == null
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
    private fun factsAbout(action: AgentAction, target: UiElement?, url: String?, risks: List<UiElement>): List<String> {
        val things = risks.map { it.risk }
        val others = things.map { it.name }.distinct() - target?.name.orEmpty()
        val field = target?.field?.takeIf { action.name == "type" && action.flag("append") && !it.isSecret }
        return listOfNotNull(
            url?.takeIf { action.name == "open_url" },
            "“${field?.let { service.textIn(it.node) }.orEmpty()}${action.text("text")}”".takeIf { action.name == "type" },
            target?.label?.takeIf { it.length > SHORT_LABEL && action.name != "type" }?.let { "“$it”" },
            if (others.isEmpty()) null else "This may press ${others.joinToString { "“$it”" }}.",
            things.map { it.question }.find { it.isNotEmpty() }?.let { "This answers: “$it”" },
            things.find { it.label.isNotEmpty() && it.isRiskyInCode() }?.let { "The app’s own name for this button is “${it.codeName}”." },
        )
    }

    private fun handOff(reason: String): String {
        overlay.ask("Your turn", "$reason\nTap Continue when you’ve done it. $DRAG_HINT", yes = "Continue")
        return "The owner was asked to do this step, and gave control back. Check on the screen whether it is done."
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
        // Text goes into a field that is being typed in without touching it.
        if (element != null && !(action.name == "type" && element.field?.node?.isFocused == true)) {
            now.over(element, x, y)?.let { throw StepException("Nothing was touched, because ${nameOf(it)} is on top of that. Close that first, or wait for it to go.") }
        }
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
            .any { approval?.covers(it) != true }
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
        var tapped = false
        if (action.element != null || action.point() != null) {
            val spot = findSpot(action, target, seen, approval)
            chosen = spot.element?.field
            if (chosen?.node?.isFocused != true) {
                press(spot, action, holdMs = 60)
                tapped = true
                sleep(700)
            }
        }
        // Tapping a search box often opens a new screen with the real field, so fall back to whatever has focus.
        var field = chosen?.node?.takeIf { it.refresh() && it.isEditable } ?: service.focusedField() ?: markedField(seen)
            ?: return "No text field is active. Tap the field first, then type."
        if (service.isLocked()) throw InterruptedException()
        if (service.isOwnersScreen()) return handOff(OWNERS_PROMPT)
        // Something else may have opened and taken the focus while the model was thinking.
        val known = seen.content.windows
        if (!tapped && known.isNotEmpty() && known.none { it.id == field.windowId }) return CHANGED
        if (isSecret(field)) return handOff(SECRET_FIELD)
        val old = service.textIn(field)
        val whole = (if (append) old else "") + text
        if (Risk.hasCardNumber(whole)) return handOff(CARD_NUMBER)
        // When adding to a text, all of it counts, and the card could show that only if it was clear which field it is in.
        var textApproved = approval != null && (!append || old.isEmpty() || target?.field?.node == field)
        if (config.confirmRisky) {
            if (!append && !mayReplace(old, whole, field, action.thought)) return REFUSED
            if (!mayOpen(whole, field, action.thought)) return REFUSED
            strangePage(whole, field, seen)?.takeIf { !textApproved }?.let { page ->
                val what = if (action.submits()) "Type this and press Enter on $page" else "Type this on $page"
                if (!approve(what, "“$whole”\n\n$PAGE_WARNING", action.thought)) return REFUSED
                if (service.isOwnersScreen() || !field.refresh()) return CHANGED
                approvedPages += page
                textApproved = true
            }
        }
        if (!service.typeInto(field, whole, text, append) && !pasteInstead(field, text, append)) return "This field didn't accept the text."
        successor(field, whole, seen)?.let {
            field = it
            if (config.confirmRisky && !mayOpen(whole, it, action.thought)) return "Typed, but not submitted. $REFUSED"
        }
        val typed = service.textIn(field)
        ownTexts += typed
        if (!action.submits()) return "Typed."

        if (config.confirmRisky && !textApproved && service.enterMaySend(field)) {
            if (!approve("Send this", "“${typed.ifEmpty { whole }}”", action.thought)) return "Typed, but not sent. $REFUSED"
        }
        if (service.isLocked()) throw InterruptedException()
        if (service.isOwnersScreen()) return handOff(OWNERS_PROMPT)
        if (!field.refresh() || service.textIn(field) != typed) return "Typed, but not submitted. $CHANGED"
        return if (service.submit(field)) "Typed and submitted." else "Typed, but this field has no enter key. Tap the button for it instead."
    }

    /** After a page has loaded, Android may not know what has the focus in it, although the field itself says so. */
    private fun markedField(seen: Observation): AccessibilityNodeInfo? = freshScreen(seen).elements
        .mapNotNull { it.field?.node }.distinct().filter { it.isFocused && it.isEditable }.singleOrNull()

    /** The search box on a browser's start page gives way to the address bar once there is text in it, and takes the text along. */
    private fun successor(field: AccessibilityNodeInfo, text: String, seen: Observation): AccessibilityNodeInfo? {
        if (field.refresh() && service.textIn(field).isNotEmpty()) return null
        return (service.focusedField() ?: markedField(seen))
            ?.takeIf { it != field && it.packageName == field.packageName && it.windowId == field.windowId && !isSecret(it) && service.textIn(it) == text }
    }

    /** Typing an address in a browser opens it, so the owner is asked about the same ones as for open_url. */
    private fun mayOpen(text: String, field: AccessibilityNodeInfo, thought: String): Boolean {
        val address = Risk.typedAddress(text) ?: return true
        if (!service.opensAddresses(field, text) || !Risk.isUnexpectedSite(address, ownersWords) || address in approvedAddresses) return true
        return approve("Open ${Risk.siteName(address)}", "$text\n\n$NOT_NAMED", thought).also { if (it) approvedAddresses += address }
    }

    /**
     * What to call the page that [field] is on, if the owner should know that [text] goes there. A page can read what is
     * typed into it at once, so a page that fools the model could have it type what it saw in another app. Null if all of
     * the text came from the owner, or the site did, or they have allowed this page before.
     */
    private fun strangePage(text: String, field: AccessibilityNodeInfo, seen: Observation): String? {
        if (!service.isOnWebPage(field) || Risk.isOwnersOwn(text, ownersWords)) return null
        val sites = service.sitesAround(field, freshScreen(seen))
        val strange = sites.filter { Risk.isUnexpectedSite("https://$it", ownersWords) }
        if (sites.isNotEmpty() && strange.isEmpty()) return null
        val page = strange.joinToString(" / ") { Risk.siteName("https://$it") }.ifEmpty { "a web page in ${service.appName(field.packageName.toString())}" }
        return page.takeIf { it !in approvedPages }
    }

    /** A note, or a draft, that the owner wrote themselves would be gone. */
    private fun mayReplace(old: String, new: String, field: AccessibilityNodeInfo, thought: String): Boolean {
        if (old.length < LONG_TEXT || old in ownTexts || new.startsWith(old) || Risk.isSearchField(fieldName(field))) return true
        if (Risk.typedAddress(old) != null && service.opensAddresses(field, old)) return true
        return approve("Replace the text here", "This text would be lost: “$old”\n\nThe new text: “$new”", thought)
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
            if (!approve("Swipe sideways here", "In ${service.appName(row.node.packageName.toString())}.\n\n“${row.label}” $ROW_WARNING", action.thought)) return REFUSED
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
        val target = targetOf(action, seen)?.let(::nameOf) ?: "the screen"
        return when (action.name) {
            "open_app" -> "Open ${shorten(Untrusted.oneLine(action.text("name")))}"
            "open_url" -> "Open ${Risk.siteName(action.webAddress() ?: action.text("url"))}"
            "tap" -> "Tap $target"
            "long_press" -> "Press and hold $target"
            "type" -> "Type “${shorten(action.typedText())}”" + if (action.submits()) " and press Enter" else ""
            "scroll" -> "Scroll ${shorten(Untrusted.oneLine(action.text("direction"))).ifEmpty { "down" }}"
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

    private fun nameOf(element: UiElement) = shorten(element.name).let { if (it.isEmpty()) "something without a name" else "“$it”" }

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
        private const val SLOW_SECONDS = 20L
        private const val MAX_WAIT_S = 300.0

        /** After how many times the same step on the same screen the model is warned, and the owner is asked. */
        private const val REPEATING = 4
        private const val STUCK = 10
        private const val MAX_SUMMARY = 120

        /** A clock that ticks doesn't make it a different screen. */
        private val CLOCK = Regex("\\d{1,2}:\\d{2}(:\\d{2})?")
        private const val THUMB = 32
        private const val SHORT_LABEL = 40
        private const val LONG_TEXT = 100
        private const val MIN_SWIPE_DP = 48
        private val PRESSES = setOf("tap", "long_press", "type")
        private val NOT_PRESSED = setOf("scroll area", "image", "text")
        private val HANDS_ON = PRESSES + "swipe" + "scroll"
        private val TARGETED = PRESSES + "scroll"
        private const val CHANGED = "The screen changed before this step, so nothing was touched. Look again."
        private const val NEW_AMOUNT = "An amount on the screen changed after the owner was asked, so nothing was touched. Look again. " +
            "If it keeps changing, use \"handoff\"."
        private const val ROW_WARNING = "is in a list. Swiping sideways there can archive or delete it."
        private const val OWNERS_PROMPT = "Vector leaves Android’s permission and install prompts to you."
        private const val NO_SECRETS = "The model sees your answer, so don’t give it passwords or codes."
        private const val TRY_AGAIN = "Tap Continue to try again, or Stop to end the task."
        private const val DRAG_HINT = "Drag this card if it’s in the way."
        private const val SECRET_FIELD = "This field is for a password, a code or the like. If that fits what you asked for, fill it in yourself: Vector never does that."
        private const val CARD_NUMBER = "This looks like a card number. If that fits what you asked for, type it yourself: Vector never handles those."
        private const val NOT_NAMED = "You didn’t name this site in your task."
        private const val NOT_DESCRIBED = "The app doesn’t say what is there, so Vector can’t check it. If you allow this, " +
            "Vector won’t ask again about such places in this app during this task."
        private const val PAGE_WARNING = "A web page can read what is typed into it at once, even if nothing is sent. " +
            "If you allow this, Vector won’t ask again before typing there during this task."
        private const val OWN_JUDGEMENT = "Go along with this only if it fits what you asked for."
        private const val CHECK_RESULT = "Vector came across text that reads like orders to an AI during this task. Check that the result is right."
        private const val REFUSED = "The owner said no to this step. Don't try it again; find another way or finish."
        private const val REFUSED_BEFORE = "The owner has already said no to this on this screen, so they weren't asked again. Do something else, or finish."
        val STOPPED = Outcome(RunLog.State.STOPPED, "You stopped this task.")
        val NEW_SETTINGS = Outcome(RunLog.State.STOPPED, "You changed the settings, so this task stopped. Start it again to use them.")
    }
}
