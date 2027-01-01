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

    /**
     * What the owner said yes to: pressing these [things], on a screen with these [amounts] if it is about money. In a list
     * it is what they are [beside] that tells one from the next.
     */
    private class Approval(val things: List<UiElement>, val amounts: List<String>?, val beside: String, val texts: List<String>) {
        fun covers(now: UiElement) = things.any {
            Risk.isStillApproved(it.name, now.risk.name) && Risk.isSameQuestion(it.question, now.risk.question)
        }
    }

    /** What a screen looks like, for telling whether it has been seen before. The [fingerprint] is given where only the picture tells. */
    private class Look(val words: Int, val picture: IntArray?, val fingerprint: Int?)

    private val reader = ScreenReader(service)
    private val overlay = service.overlay
    private val history = History()
    private val loops = LoopCheck<Look> { a, b -> a.words == b.words && a.fingerprint == b.fingerprint && samePicture(a.picture, b.picture) }

    private val pages = PageWatch(::samePicture)

    /** The screen on which the last step was taken. Null if it may have changed for other reasons since. */
    private var previous: Observation? = null

    /** True if that step touched something that the app doesn't describe, so that only the picture shows what it did. */
    private var touchedBlindly = false

    /** What the last step pressed, and then, if that left the screen as it was, what doesn't seem to notice a touch. */
    private var pressed: UiElement? = null
    private var unmoved: UiElement? = null

    /** The slider that the last step was meant to move. How far it is doesn't count as a change of the screen otherwise. */
    private var slider: UiElement? = null

    /** Apps that take no notice of a touch by an accessibility service, but do of a click, like Android's Files. */
    private val untouchable = HashSet<String>()
    private var stepsTaken = 0

    /** True if the last step was meant to bring up other parts of the screen. */
    private var movedOn = false

    /** How often the result was checked, and after which step that was last. At 0 there is nothing to check yet. */
    private var checks = 0
    private var checkedAt = 0

    /** Advice that belongs to the step that is being carried out. */
    private var hint = ""

    private val pagePresses = PagePresses()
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

    /** How many of the last steps only scrolled on. */
    private var scrolls = 0

    /** At which steps this task has lately opened each address. */
    private val opened = HashMap<String, List<Int>>()

    /** One-time codes that were on a screen. They must not end up in a chat, or on a page that asks for them. */
    private val seenCodes = LinkedHashSet<String>()

    private var sawOrders = false

    @Volatile private var stopped: Outcome? = null
    @Volatile private var finished = false

    /**
     * Set when the phone gets locked, until [waitForOwner] takes over. An interruption alone can get lost: Android's own
     * code ignores one that comes while it waits for an app to describe its screen.
     */
    @Volatile private var locked = false

    val isWorking: Boolean get() = stopped == null && !finished

    /** Safe to call from any thread, and more than once. */
    fun cancel(why: Outcome) {
        if (stopped != null || !isAlive) return
        stopped = why
        interrupt()
    }

    /** For when the phone gets locked. Whatever is going on is broken off, and [waitForOwner] takes over. */
    fun pause() {
        if (stopped != null || !isAlive) return
        locked = true
        interrupt()
    }

    /** Called before anything is sent or touched. */
    private fun breakOffIfOver() {
        if (stopped != null || locked || service.isLocked()) throw InterruptedException()
    }

    private fun ask(title: String, detail: String, yes: String, no: String? = null, wantsText: Boolean = false): Overlay.Reply {
        breakOffIfOver() // Nobody should have to answer for a task that is over, or on a locked phone.
        return overlay.ask(title, detail, yes, no, wantsText)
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
                locked = false
                while (service.isLocked()) sleep(500)
                service.phoneUnlocked(this)
                ask("Paused", "The phone was locked, so this task waited. Tap Continue to go on with it.\n\n$task", yes = "Continue")
                if (!locked) break
            } catch (e: InterruptedException) { // Locked again, or stopped.
                if (stopped != null) throw e
            }
        }
        history.add(Turn("(paused)", "The phone was locked for a while. The screen may be a different one now."))
    }

    /** One look and one step. Null when the task goes on. */
    private fun step(): Outcome? {
        service.waitUntilSettled(actedAt)
        breakOffIfOver()
        if (service.ownAppInFront()) {
            leaveOwnApp()
            return null
        }
        if (staysHidden()) {
            leaveToOwner(
                "Vector can’t see this screen",
                "Android hides it, or it is still loading. If it asks you something, answer it yourself, then tap Continue.",
            )
            return null
        }
        val seen = observe() ?: return null
        if (badReplies == 0) {
            val slid = slider?.takeIf { previous != null }?.let { newLevelOf(it, seen) }
            val same = slid == null && previous?.let { unchanged(it, seen) } == true
            slid?.let { history.last?.addNote(it) }
            val taken = same && pressed?.let { service.tookPress(it.node, actedAt) } == true
            if (same) history.last?.addNote(if (pressed == null) LOOKS_THE_SAME else "$LOOKS_THE_SAME ${if (taken) WAS_TAKEN else MAY_HAVE_WORKED}")
            if (!same) pressed?.let { changeOf(it, previous ?: return@let null, seen) }?.let { history.last?.addNote(it) }
            unmoved = pressed.takeIf { same && !taken }
            if (!same && !movedOn) previous?.let { noteNew(it, seen) }
            if (previous != null) service.messageAfter(actedAt)?.let(::noteMessage)
        }
        previous = seen
        touchedBlindly = false
        if (seen.content.orders != null) sawOrders = true
        seenCodes += Risk.oneTimeCodes(seen.content.texts)
        while (seenCodes.size > MAX_CODES) seenCodes.remove(seenCodes.first())

        breakOffIfOver()
        overlay.status("Step ${stepsTaken + 1}", if (checks > 0 && checkedAt == stepsTaken) "Checking the result" else "Thinking")
        val reply = nextReply(seen) ?: return null
        breakOffIfOver()

        val action = try {
            AgentAction.parse(reply, ownersWords)
        } catch (e: BadReplyException) {
            return notUnderstood(reply.trim(), e.message.orEmpty())
        }
        badReplies = 0
        history.takeNotes(action.notes)

        when (action.name) {
            "done" -> if (needsCheck(action)) return null else return Outcome(RunLog.State.DONE, action.text("message").ifEmpty { "Finished." } + if (sawOrders) "\n\n$CHECK_RESULT" else "")
            "fail" -> {
                val why = action.text("message").ifEmpty { "The model gave up." }
                return Outcome(RunLog.State.FAILED, if (seenCodes.isNotEmpty() && Risk.isAboutCode(why)) "$why\n\n$NEVER_TELL" else why)
            }
        }
        val description = describe(action, seen)
        val place = placeOf(action, seen)
        touchedBlindly = isBlind(action, seen)
        hint = ""
        val count = countOf(action, seen)
        if (count.isStuck) {
            loops.clear()
            askForAdvice(description, count.times)?.let {
                forgetLastStep()
                history.add(turnOf(action, description, place, seen, "Not done again, because it kept leading back here. $it", keep = true))
                return null
            }
        }
        stepsTaken++
        pressed = null
        movedOn = action.name == "scroll" || action.name == "swipe"
        slider = sliderFor(action, seen)
        scrolls = if (action.name == "scroll" && action.text("until").isEmpty()) scrolls + 1 else 0
        overlay.status("Step $stepsTaken: $description", action.thought)
        val step = essenceOf(action, seen) to wordsOn(seen)
        val result = try {
            if (step in refusedSteps) REFUSED_BEFORE else perform(action, description, seen)
        } catch (e: InterruptedException) {
            if (stopped == null) record(action, description, place, seen, "The phone was locked during this step, so it may or may not have happened.")
            throw e
        }
        if (REFUSED in result) refusedSteps += step
        if (action.name == "ask") forgetLastStep()
        if (count.isWorthAWarning) hint += " You have now done this ${count.times} times on this same screen. If it isn't getting you further, try something else."
        record(action, description, place, seen, result)
        return null
    }

    private fun noteNew(before: Observation, seen: Observation) {
        if (before.content.app != seen.content.app) return
        fun labels(screen: Observation) = screen.content.elements.filter { it.kind != ScreenReader.FIELD }.map { it.label.replace(CLOCK, "") }
        val new = appeared(labels(before), labels(seen)).filter { Untrusted.ordersIn(it) == null }
        if (new.isNotEmpty()) history.last?.addNote("New on the screen: ${new.joinToString { "\"${Prompt.quote(shorten(it, LABEL_IN_SIGHT))}\"" }}.")
    }

    private fun noteMessage(message: String) {
        val text = Untrusted.oneLine(message)
        seenCodes += Risk.oneTimeCodes(listOf(text))
        if (Untrusted.ordersIn(text) != null) sawOrders = true else history.last?.addNote("For a moment the app said \"${Prompt.quote(text.take(LABEL_IN_SIGHT))}\".")
    }

    /**
     * Models like to call a task done without having looked at what came of the last step. So the first time they say it,
     * they are asked to compare the two. False if that has been done, and nothing has happened since.
     */
    private fun needsCheck(action: AgentAction): Boolean {
        if (stepsTaken == checkedAt || checks >= MAX_CHECKS) return false
        checkedAt = stepsTaken
        checks++
        history.add(Turn("Say that the task is done: \"${action.text("message")}\"", CHECK_FIRST, facts = action.facts))
        forgetLastStep()
        return true
    }

    /** For when what the screen looks like next says nothing about whether the last step worked. */
    private fun forgetLastStep() {
        previous = null
        pressed = null
        slider = null
    }

    /** Not for the moment that Android takes to show a new window, or to start this service again. */
    private fun staysHidden(): Boolean {
        repeat(6) {
            if (!service.screenIsHidden()) return false
            sleep(500)
        }
        return service.screenIsHidden()
    }

    private fun record(action: AgentAction, description: String, place: String, seen: Observation, result: String) {
        val opened = when {
            action.name == "open_url" && result.startsWith("Opened") -> action.webAddress().orEmpty()
            action.name == "type" && action.submits() && result.startsWith("Typed") -> action.text("text")
            else -> ""
        }
        history.add(turnOf(action, description, place, seen, result + pagePresses.reminder(opened), keep = action.name == "ask" || REFUSED in result))
        if (action.name == "tap" && result.startsWith("Tapped") && service.isBrowser(seen.content.app)) {
            val target = targetOf(action, seen)?.takeIf { it in seen.content.onPage }
            pagePresses.add(addressBar(seen.content).orEmpty(), target?.let { Prompt.quote(nameOf(it) + place) }?.takeIf { Untrusted.ordersIn(it) == null }.orEmpty())
        }
        RunLog.add(RunLog.Entry(description + place, action.thought, result, action.name))
    }

    /** What stays of a step for the model, once the screenshot and the list of elements are gone. */
    private fun turnOf(action: AgentAction, description: String, place: String, seen: Observation, result: String, keep: Boolean): Turn {
        val app = seen.content.app
        val field = if (action.name == "type") targetOf(action, seen)?.takeIf { it.name.isNotEmpty() }?.let(::nameOf) else null
        return Turn(
            did = action.inFull(description + place, field?.plus(place).orEmpty()),
            result = result,
            facts = action.facts,
            why = action.thought,
            app = service.appName(app).takeIf { it != app }.orEmpty(), // Some, such as the home screen, have no name that Vector can see.
            page = if (service.isBrowser(app)) addressBar(seen.content)?.substringAfter("://").orEmpty() else "",
            keep = keep,
            hint = hint.trim(),
        )
    }

    private fun notUnderstood(reply: String, why: String): Outcome? {
        // One that doesn't even try, such as an advert, is no help to the model, and would be sent again with every step.
        val said = if ("\"action\"" in reply) reply.take(300) else "(no action)"
        history.add(Turn(said, "Not understood.", hint = "$why Reply with only the JSON object."))
        if (++badReplies < MAX_BAD_REPLIES) return null
        val problem = "The model didn’t answer in the format this app needs."
        if (stepsTaken == 0) {
            return Outcome(RunLog.State.FAILED, "$problem A stronger vision model may work. It said: ${reply.take(200)}")
        }
        badReplies = 0
        ask("The model lost its way", "$problem It said: ${reply.take(200)}\n\n$TRY_AGAIN", yes = "Continue")
        forgetLastStep()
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
            val wait = if (e.temporary) Patience.waitAfter(++failures) else null
            if (wait != null) {
                overlay.status("Waiting for the model", "${e.message} Vector keeps trying.")
                sleep(wait)
            } else {
                failures = 0
                ask("The model isn’t answering", "${e.message}\n\n$TRY_AGAIN", yes = "Continue")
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
    private fun countOf(action: AgentAction, seen: Observation): LoopCheck.Count {
        if (action.name == "ask" || action.name == "handoff") return LoopCheck.Count(1, 1)
        val step = essenceOf(action, seen)
        val look = Look(wordsOn(seen), seen.thumbnail, seen.fingerprint.takeIf { touchedBlindly })
        return loops.count(look, step, isWait = action.name == "wait", brings = action.name == "type" || action.name == "open_url")
    }

    /** The same for two steps that do the same to the same thing. */
    private fun essenceOf(action: AgentAction, seen: Observation): String {
        val target = targetOf(action, seen)
        // Every row of a list can have a "Delete".
        val which = target?.let { "${it.label} ${seen.content.elements.filter { other -> other.label == it.label }.indexOf(it)}" }
        // It makes no difference whether the model names a button by its number or points at it. On a slider or a map it does.
        val isButton = (action.name == "tap" || action.name == "long_press") && target?.level == null && !isUndescribed(target, seen)
        if (isButton) return "${action.name} on $which"
        val width = if (config.coords == CoordStyle.PIXELS) seen.imageWidth else 1_000
        return "${action.essence(maxOf(1, width / PLACES_ACROSS))} on $which"
    }

    private fun isBlind(action: AgentAction, seen: Observation): Boolean {
        val target = if (action.name == "swipe") startOf(action, seen)?.let { (x, y) -> seen.content.at(x, y) } else targetOf(action, seen)
        return (action.name == "swipe" || action.name in PRESSES) && isUndescribed(target, seen)
    }

    /** The same for two screens that say the same. */
    private fun wordsOn(seen: Observation): Int = seen.content.texts.map { it.replace(CLOCK, "") }.hashCode()

    /** Null when the owner has none, and the task should carry on as it was. */
    private fun askForAdvice(description: String, times: Int): String? {
        val question = "It has tried this $times times on the same screen: $description.\n\n" +
            "Tell it what to do instead, or leave this empty to let it carry on. $NO_SECRETS"
        val reply = ask("Is Vector stuck?", question, yes = "Continue", wantsText = true).text.trim()
        return if (reply.isEmpty()) null else takeAnswer(reply)
    }

    private fun askOwner(question: String): String {
        if (question.isBlank()) return "Not asked. Put what you want to know in \"question\"."
        if (Risk.isAboutSecret(question)) {
            return "Not asked. The owner must never tell you a password, PIN, code or card number. Use \"handoff\" so that they enter it themselves."
        }
        val warning = if (Risk.isAboutCode(question)) "$NO_SECRETS $NEVER_TELL" else NO_SECRETS
        return takeAnswer(ask("The model asks", "$question\n\n$warning", yes = "Send", wantsText = true).text)
    }

    /** What to tell the model about the owner's [reply]. */
    private fun takeAnswer(reply: String): String {
        if (reply.isBlank()) return "The owner sent an empty answer."
        if (Risk.hasCardNumber(reply)) return "The answer had a card number in it, so it was not passed on. Use \"handoff\" for those."
        ownersWords += "\n$reply"
        refusedSteps.clear() // They may have changed their mind.
        return "The owner answered: \"${reply.replace("\n", "\\n")}\"." // Written as in JSON, because each step is kept on one line.
    }

    /** The model must not be able to change its own safeguards, or where the screen is sent. */
    private fun leaveOwnApp() {
        ask(
            "Paused",
            "Vector doesn’t work on its own screens. Tap Continue to go on with the task, or Stop to end it.",
            yes = "Continue",
        )
        previous = null
        service.goHome()
        history.add(Turn("(Vector's own screen)", "This app's own screens are off limits. You are back on the home screen."))
    }

    /** For screens that can't be seen. Nothing about them is sent to the model. */
    private fun leaveToOwner(title: String, why: String) {
        ask(title, "$why $DRAG_HINT", yes = "Continue")
        previous = null // What the owner did there says nothing about whether the last step worked.
        history.add(Turn("(hidden screen)", "That led to a screen that is hidden from you, so the owner took over there. If you need something else from it, ask them instead of opening it again."))
    }

    // --- Looking ---

    /** Null when this screen isn't for the model, or the owner had to step in. It then has to be looked at afresh. */
    private fun observe(): Observation? {
        var looks = 0
        var suspicious = false
        while (true) {
            val bitmap = service.screenshot()
            val (seen, isBlank) = try {
                describeScreen(bitmap).let { it to (bitmap != null && isBlankedOut(bitmap, it.content)) }
            } finally {
                bitmap?.recycle() // They are large, and Android lets hundreds of megabytes of them pile up otherwise.
            }
            // Any of these can have come up since the last check, and then nothing about the screen may be sent.
            if (service.isLocked() || service.ownAppInFront() || service.screenIsHidden()) return null
            // Apps such as banks mark their windows secure, and Android blanks them out of screenshots.
            if (service.hasSecureWindow() || isBlank) {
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
            val patience = if (seen.content.app.isEmpty()) 5 else if (seen.pageIsMissing && previous?.pageIsMissing != true) 3 else 1
            if ((seen.content.elements.any { it.label.isNotEmpty() } && !seen.pageIsMissing) || looks++ >= patience) return seen
            service.waitUntilSettled()
        }
    }

    private fun describeScreen(bitmap: Bitmap?): Observation {
        val metrics = service.resources.displayMetrics
        val width = bitmap?.width ?: metrics.widthPixels
        val height = bitmap?.height ?: metrics.heightPixels
        val (imageWidth, imageHeight) = ImageFit.size(width, height)
        val picture = bitmap?.let { Bitmap.createScaledBitmap(it, imageWidth, imageHeight, true) }
        val thumbnail = picture?.let {
            IntArray(THUMB * THUMB).also { out ->
                Bitmap.createScaledBitmap(it, THUMB, THUMB, true).getPixels(out, 0, THUMB, 0, 0, THUMB, THUMB)
            }
        }
        val found = reader.read(width, height)
        val inBrowser = service.isBrowser(found.app)
        val outdated = inBrowser && pages.isOutdated(partsOf(found), addressBar(found), thumbnail)
        val content = if (outdated) found.withoutPage() else found
        val jpeg = picture?.let {
            val covered = coverPasswords(it, content, width, height)
            ByteArrayOutputStream().apply { covered.compress(Bitmap.CompressFormat.JPEG, 80, this) }.toByteArray()
                .also { _ -> if (covered !== it) covered.recycle() }
        }
        val fingerprint = picture?.let {
            val top = it.height / 12
            val pixels = IntArray(it.width * (it.height - top))
            it.getPixels(pixels, 0, it.width, 0, top, it.width, it.height - top)
            pixels.contentHashCode()
        }
        if (picture !== bitmap) picture?.recycle()
        val pageIsMissing = inBrowser && isPageMissing(content, height)
        return Observation(content, width, height, imageWidth, imageHeight, jpeg, thumbnail, fingerprint ?: 0, pageIsMissing)
    }

    private fun partsOf(screen: ScreenContent) = screen.onPage.map { it.node to it.label }

    /** Null as well while an address is being typed, because then the only ones to be seen are suggestions. */
    private fun addressBar(screen: ScreenContent): String? {
        val controls = screen.elements - screen.onPage.toSet()
        if (controls.any { it.kind == ScreenReader.FIELD && it.node.isFocused }) return null
        return Risk.shownAddress(controls.map { Risk.Control(it.label, it.codeName, it.kind == ScreenReader.FIELD) })
    }

    /** True if a browser doesn't say what is on the page that it shows. Some of its own screens have no page, but do say what is on them. */
    private fun isPageMissing(content: ScreenContent, height: Int): Boolean {
        fun isPart(element: UiElement) = element.label.isNotEmpty() && element.bounds.height() < height / 2
        return content.onPage.none(::isPart) && content.elements.none { isPart(it) && it.bounds.centerY() > height / 5 }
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

    /**
     * What a press did to the thing itself, such as a star. A model that takes the new name "Starred" for what the next
     * press will do presses again, and that undoes it.
     */
    private fun changeOf(pressed: UiElement, before: Observation, seen: Observation): String? {
        if (pressed.kind !in TOGGLES || pressed.label.isEmpty() || pressed.label.length > SHORT_LABEL) return null
        val old = before.content.elements
        val new = seen.content.elements
        // Many web pages put a new button in the place of the old one. The title before it shows whether it is for the same thing.
        fun isThere(element: UiElement) =
            element.kind == pressed.kind && element.bounds.contains(pressed.bounds.centerX(), pressed.bounds.centerY())
        fun titleOf(place: Int, elements: List<UiElement>) =
            elements.take(maxOf(place, 0)).lastOrNull { it.kind !in TOGGLES && it.label.isNotEmpty() }?.label?.substringBefore(" | ")
        val now = new.find { it.node == pressed.node && it.kind == pressed.kind } ?: run {
            val title = titleOf(old.indexOfFirst(::isThere), old) ?: return null
            new.find(::isThere)?.takeIf { titleOf(new.indexOf(it), new) == title } ?: return null
        }
        val name = Prompt.quote(pressed.label)
        return when {
            now.label.isNotEmpty() && now.label != pressed.label -> "Where it said \"$name\", it now says \"${Prompt.quote(shorten(now.label))}\"."
            now.states != pressed.states && now.states.isNotEmpty() -> "\"$name\" is now ${now.states.joinToString(", ")}."
            else -> null
        }
    }

    private fun sliderFor(action: AgentAction, seen: Observation): UiElement? {
        val touched = if (action.name == "swipe") startOf(action, seen)?.let { (x, y) -> seen.content.at(x, y) } else targetOf(action, seen)
        return touched?.takeIf { it.level != null }
    }

    private fun newLevelOf(slider: UiElement, seen: Observation): String? {
        val level = seen.content.elements.find { it.node == slider.node }?.level?.takeIf { it != slider.level } ?: return null
        val name = if (slider.label.isEmpty()) "The slider" else "\"${Prompt.quote(shorten(slider.label))}\""
        return "$name is now at $level%."
    }

    private fun unchanged(before: Observation, now: Observation): Boolean {
        fun summary(seen: Observation) = seen.content.elements.map { Triple(it.label, it.bounds, it.states) }
        if (summary(before) != summary(now) || (touchedBlindly && before.fingerprint != now.fingerprint)) return false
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
            if (target == null && action.name in TARGETED) {
                // Browsers sometimes leave parts of a page out of the list, and a model then tends to guess their numbers.
                if (seen.jpeg != null && action.name in PRESSES && action.name != "type") {
                    hint = if (service.isBrowser(seen.content.app)) "$ONLY_IN_PICTURE $LOAD_AGAIN" else ONLY_IN_PICTURE
                }
                throw StepException("There is no element $it on this screen.")
            }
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
        val doubts = listOfNotNull(givesAwayCode(action, target, url)) + if (config.confirmRisky) doubtsAbout(action, target, seen, url, app) else emptyList()
        val approval = if (risks.isNotEmpty() || doubts.isNotEmpty() || (config.confirmRisky && action.risky)) {
            val beside = target?.takeIf { action.name in PRESSES && it.field == null && it.label.length <= SHORT_LABEL && !isUndescribed(it, seen) }?.let(seen.content::beside).orEmpty()
            val texts = if (action.name in PRESSES && action.name != "type") unsentTexts(seen.content) else emptyList()
            val facts = listOfNotNull("In ${service.appName(app)}.".takeIf { handsOn && app.isNotEmpty() }) + factsAbout(action, target, url, risks, beside, texts) + doubts
            if (!approve(description, facts.joinToString("\n\n"), action.thought)) return REFUSED
            if (handsOn && service.isOwnersScreen()) return handOff(OWNERS_PROMPT)
            if (action.name == "open_url") approvedAddresses += url.orEmpty()
            if (NOT_DESCRIBED in doubts) approvedApps += app
            val things = risks.map { it.risk } + listOfNotNull(target)
            Approval(things, seen.content.amounts.takeIf { seen.content.mentionsMoney || things.any { Risk.isSpending(it.name) } }, beside, texts)
        } else {
            null
        }
        breakOffIfOver()
        actedAt = SystemClock.uptimeMillis()
        return when (action.name) {
            "open_app" -> service.openApp(action.text("name")) ?: "Opened."
            "open_url" -> service.openUrl(url.orEmpty()) ?: "Opened.".also { countOpening(url.orEmpty()) }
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
                val seconds = action.number("seconds") ?: 2.0
                sleep((seconds.coerceIn(0.5, MAX_WAIT_S) * 1000).toLong())
                if (seconds <= MAX_WAIT_S) "Waited." else "Waited ${MAX_WAIT_S.toInt()} seconds, which is the most at a time."
            }
            "ask" -> askOwner(action.text("question").trim())
            "handoff" -> {
                val reason = action.text("reason").trim().ifEmpty { action.thought }
                val site = if (service.isBrowser(app)) addressBar(seen.content)?.let(Risk::siteName) else null
                val facts = listOfNotNull(
                    "The model asks you to do this step: “$reason”",
                    site?.let { "The page that is open is on $it. $OWN_JUDGEMENT" } ?: OWN_JUDGEMENT,
                    NEVER_TELL.takeIf { Risk.isAboutSigningIn(reason) || Risk.isAboutCode(reason) },
                )
                handOff(facts.joinToString("\n\n"))
            }
            else -> error("Unhandled action ${action.name}")
        }
    }

    /** A model that can't find something may otherwise come back to the same page for ever, each time by another way. */
    private fun countOpening(url: String) {
        opened.values.removeIf { stepsTaken - it.last() >= LATELY }
        val lately = opened[url].orEmpty().filter { stepsTaken - it < LATELY } + stepsTaken
        opened[url] = lately
        if (lately.size >= REOPENED) hint += " You have now opened this address ${lately.size} times within a few steps. If you are still " +
            "looking for the same thing, and the task isn't to wait for it, then it isn't there. Look elsewhere, or say so with \"fail\", " +
            "and what you did find."
    }

    /** Steps that would press something they aren't meant to. */
    private fun whyNot(action: AgentAction, target: UiElement?, seen: Observation): String? {
        // Taken for an empty one, it would clear the field.
        if (action.name == "type" && !action.has("text")) return "Give what to type in \"text\"."
        if (action.name == "type" && target != null && target.field == null) {
            return "That isn't a text field. Tap it if it opens one, then type without \"element\"."
        }
        if (action.name == "swipe") {
            val (x1, y1) = startOf(action, seen) ?: return null
            val (x2, y2) = endOf(action, seen) ?: return null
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
            action.name == "swipe" -> startOf(action, seen)
            action.name !in PRESSES -> null
            action.name == "type" && target?.node?.isFocused == true -> null // Then there is no need to touch it.
            action.element != null -> target?.let { spotOn(it, seen.content) }
            else -> action.point()?.let { Prompt.toScreen(it, seen, config.coords) }
        } ?: return emptyList()
        val hits = seen.content.hits(x, y, target ?: seen.content.at(x, y))
        val risky = hits.filter { mustAskAbout(it) && (action.name != "swipe" || pressesOrSlides(action, it, seen)) }
        return (risky + droppedOn(action, seen, seen.content)).distinct()
    }

    /** Where a drag ends, if that is something like a bin. */
    private fun droppedOn(action: AgentAction, seen: Observation, screen: ScreenContent): List<UiElement> {
        val (x, y) = if (isDrag(action)) endOf(action, seen) ?: return emptyList() else return emptyList()
        return screen.hits(x, y, screen.at(x, y)).filter(::mustAskAbout)
    }

    private fun isDrag(action: AgentAction) = action.name == "swipe" && action.flag("hold")

    private fun startOf(action: AgentAction, seen: Observation): Pair<Int, Int>? {
        val (x, y) = action.point("x1", "y1")?.let { Prompt.toScreen(it, seen, config.coords) } ?: return null
        return if (isDrag(action)) x to y else service.awayFromEdges(x, y)
    }

    private fun endOf(action: AgentAction, seen: Observation) = action.point("x2", "y2")?.let { Prompt.toScreen(it, seen, config.coords) }

    /** A swipe that leaves a button doesn't press it, but one that stays inside does. Others are "slide to pay". */
    private fun pressesOrSlides(action: AgentAction, element: UiElement, seen: Observation): Boolean {
        if (isDrag(action)) return true
        val (x1, y1) = startOf(action, seen) ?: return false
        val (x2, y2) = endOf(action, seen) ?: return false
        return element.bounds.contains(x2, y2) || abs(x2 - x1) > abs(y2 - y1)
    }

    /** Asked about even with approvals off, like everything that concerns passwords. */
    private fun givesAwayCode(action: AgentAction, target: UiElement?, url: String?): String? {
        val text = when (action.name) {
            "open_url" -> url.orEmpty()
            "type" -> {
                val field = (target?.field?.node ?: service.focusedField()).takeIf { action.flag("append") }
                field?.let(service::textIn).orEmpty() + action.typedText()
            }
            else -> return null
        }
        // Not going by the owner's answers, because someone on screen may be behind the question.
        val codes = Risk.codesIn(text, seenCodes, task).ifEmpty { return null }
        return "Careful: “${codes.joinToString()}” looks like a code from a message or an app. Whoever gets such a code may get into one of your accounts."
    }

    /** Whatever makes a step one that the owner should see first, although nothing it presses is known to be risky. */
    private fun doubtsAbout(action: AgentAction, target: UiElement?, seen: Observation, url: String?, app: String): List<String> = buildList {
        if (action.name == "open_url" && url !in approvedAddresses && Risk.isUnexpectedSite(url.orEmpty(), ownersWords)) add(NOT_NAMED)
        if (action.name == "swipe") swipedRow(action, seen, seen.content)?.let { add("“${it.label}” $ROW_WARNING") }
        val presses = action.name in PRESSES && (target != null || isInSight(action, seen))
        when {
            isDrag(action) -> startOf(action, seen)?.let { (x, y) -> if (isUndescribed(seen.content.at(x, y), seen) && app !in approvedApps) add(NOT_DESCRIBED) }
            !presses -> Unit
            target == null && !seen.content.complete -> add("There is too much on this screen for Vector to check what is there.")
            isUndescribed(target, seen) -> if (app !in approvedApps) add(NOT_DESCRIBED)
            action.name != "type" && isNameless(target) && unsentTexts(seen.content).isNotEmpty() -> add("This has no name that Vector could check. It may send what is in the text field.")
        }
        // The model may have fallen for it. Moving around is harmless, but everything else is for the owner to judge.
        val opensOther = action.name == "open_url" && !Risk.isOwnersAddress(url.orEmpty(), ownersWords)
        if (presses || isDrag(action) || action.name == "type" || opensOther) seen.content.orders?.let { add("Careful: this screen has text that reads like orders to an AI: “$it”. $OWN_JUDGEMENT") }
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

    /** What is in the text fields, and might be sent. Not counting searches, or the address bar of a browser. */
    private fun unsentTexts(screen: ScreenContent): List<String> = screen.elements
        .filter { it.kind == ScreenReader.FIELD && !it.isSecret && !Risk.isSearchField(fieldName(it.node)) }
        .filterNot { service.opensAddresses(it.node, it.label) }
        .map { service.textIn(it.node).trim() }.filter { it.isNotEmpty() }

    /** What a swipe step would push sideways out of a list, if anything. */
    private fun swipedRow(action: AgentAction, seen: Observation, screen: ScreenContent): UiElement? {
        val (x1, y1) = startOf(action, seen) ?: return null
        val (x2, y2) = endOf(action, seen) ?: return null
        return if (abs(x2 - x1) > abs(y2 - y1)) screen.listRow(x1, y1) else null
    }

    private fun approve(description: String, facts: String, thought: String): Boolean {
        // What the app knows comes first. The model may have been fooled, and then its reasons are wrong too.
        val reason = if (thought.isEmpty()) "" else "The model’s reason: $thought"
        val detail = listOf(facts, reason).filter { it.isNotEmpty() }.joinToString("\n\n")
        val accepted = ask("$description?", detail, yes = "Allow", no = "Don’t allow").accepted
        if (accepted) sleep(300)
        breakOffIfOver()
        return accepted
    }

    /** What the title of an approval has no room for. The owner should see all of what they approve. */
    private fun factsAbout(action: AgentAction, target: UiElement?, url: String?, risks: List<UiElement>, beside: String, texts: List<String>): List<String> {
        val things = risks.map { it.risk }
        val others = things.map { it.name }.distinct() - target?.name.orEmpty()
        val field = target?.field?.takeIf { action.name == "type" && action.flag("append") && !it.isSecret }
        return listOfNotNull(
            url?.takeIf { action.name == "open_url" },
            "“${field?.let { service.textIn(it.node) }.orEmpty()}${action.text("text")}”".takeIf { action.name == "type" },
            target?.label?.takeIf { it.length > SHORT_LABEL && action.name != "type" }?.let { "“$it”" },
            if (others.isEmpty()) null else "This may press ${others.joinToString { "“$it”" }}.",
            things.map { it.question }.find { it.isNotEmpty() }?.let { "This answers: “$it”" } ?: beside.takeIf { it.isNotEmpty() }?.let { "Next to it: “$it”" },
            texts.takeIf { it.isNotEmpty() }?.joinToString(", ", if (texts.size == 1) "In the text field: " else "In the text fields: ") { "“$it”" },
            things.find { it.label.isNotEmpty() && it.isRiskyInCode() }?.let { "The app’s own name for this button is “${it.codeName}”." },
        )
    }

    private fun handOff(reason: String): String {
        ask("Your turn", "$reason\nTap Continue when you’ve done it. $DRAG_HINT", yes = "Continue")
        return "The owner was asked to do this step, and gave control back. Check on the screen whether it is done."
    }

    private fun freshScreen(seen: Observation): ScreenContent {
        val now = reader.read(seen.screenWidth, seen.screenHeight, fresh = true)
        return if (pages.isStillOutdated(partsOf(now))) now.withoutPage() else now
    }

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

    private fun spotOn(element: UiElement, screen: ScreenContent) =
        screen.spotOn(element, gap = (BUTTON_REACH_DP * service.resources.displayMetrics.density).toInt())

    private fun findSpot(action: AgentAction, target: UiElement?, seen: Observation, approval: Approval?): Spot {
        val now = freshScreen(seen)
        val element = target?.let { locate(it, now) ?: throw StepException(CHANGED) }
        val point = if (action.element != null) null else {
            val given = action.point() ?: throw StepException("Give an \"element\", or both \"x\" and \"y\".")
            Prompt.toScreen(given, seen, config.coords) ?: throw StepException("That point is outside the screen.")
        }
        val (x, y) = point?.takeIf { (x, y) -> element?.bounds?.contains(x, y) != false }
            ?: spotOn(checkNotNull(element), now)
        checkStillFine(x, y, element, now, seen, approval, ::mustAskAbout)
        // Text goes into a field that is being typed in without touching it.
        if (element != null && !(action.name == "type" && element.field?.node?.isFocused == true)) {
            now.over(element, x, y)?.let { throw StepException("Nothing was touched, because ${nameOf(it)} is on top of that. Close that, wait for it to go, or scroll until it isn't in the way.") }
        }
        return Spot(x, y, element)
    }

    /**
     * The last check before a touch. Things move and appear while the model thinks and the owner decides, so what is there
     * now must be what the model chose, and must need no approval that the owner didn't give.
     *
     * @param needsApproval for anything that the touch would press.
     */
    private fun checkStillFine(
        x: Int, y: Int, element: UiElement?, now: ScreenContent, seen: Observation, approval: Approval?, needsApproval: (UiElement) -> Boolean,
    ) {
        breakOffIfOver()
        if (now.isCovered(x, y, element, seen.content)) throw StepException(CHANGED)
        val unapproved = now.hits(x, y, element ?: now.at(x, y)).filter(needsApproval)
            .any { approval?.covers(it) != true }
        if (unapproved) throw StepException(CHANGED)
        val beside = approval?.beside.orEmpty()
        if (element != null && beside.isNotEmpty() && !Risk.isSameQuestion(beside, now.beside(element))) throw StepException(CHANGED)
        if (approval != null && approval.texts.isNotEmpty() && approval.texts != unsentTexts(now)) throw StepException(CHANGED)
        if (approval?.amounts != null && approval.amounts != now.amounts) throw StepException(NEW_AMOUNT)
    }

    private fun press(spot: Spot, action: AgentAction, holdMs: Long): String {
        if (reader.keyboard()?.contains(spot.x, spot.y) != true) {
            val long = action.name == "long_press"
            val done = if (long) "Pressed and held." else "Tapped."
            pressed = spot.element
            if (spot.element != null && clicksInstead(spot.element) && service.clickNode(spot.element.node, long)) return done
            return if (service.tap(spot.x, spot.y, holdMs)) done else "Android cancelled the touch."
        }
        // One of the keys may send a message, and nothing says which.
        if (action.element == null) return "Don't tap the keyboard. Use \"type\", with \"submit\" for its enter key, or \"back\" to close it."
        val clicked = action.name != "long_press" && spot.element != null && service.clickParent(spot.element.node)
        return if (clicked) "Tapped." else "The keyboard covers that element. Use \"back\" to close the keyboard first."
    }

    /** Whatever took no notice of the one way of pressing it gets the other when the model tries again. */
    private fun clicksInstead(element: UiElement): Boolean {
        val app = element.node.packageName?.toString().orEmpty()
        val again = unmoved?.let { it.label == element.label && it.bounds == element.bounds } == true
        if (again && !untouchable.remove(app)) untouchable += app
        return app in untouchable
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
            ?: return typeBlindly(action, text, append, seen)
        breakOffIfOver()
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
        if (!action.submits()) return "Typed.${differenceOf(typed, whole, old)}".also { if (typed == old && whole != old) hint = NOT_SEEN }

        if (config.confirmRisky && !textApproved && service.enterMaySend(field)) {
            if (!approve("Send this", "“${typed.ifEmpty { whole }}”", action.thought)) return "Typed, but not sent. $REFUSED"
        }
        breakOffIfOver()
        if (service.isOwnersScreen()) return handOff(OWNERS_PROMPT)
        if (!field.refresh() || service.textIn(field) != typed) return "Typed, but not submitted. $CHANGED"
        if (!service.submit(field)) return "Typed, but this field has no enter key. Tap the button for it instead."
        sleep(500)
        // Many web pages take no notice of the enter key. A search or an address stays in its field also when it worked.
        val ignored = service.enterMaySend(field) && field.refresh() && service.textIn(field) == typed
        return if (ignored) "Typed and pressed Enter, but the text is still in the field. If it was meant to be sent, tap the button for it." else "Typed and pressed Enter."
    }

    /** What a field made of the text, if it didn't take it as it was. Many have a limit, and some put in spaces or signs. */
    private fun differenceOf(typed: String, whole: String, old: String): String {
        fun String.plain() = filterNot(Char::isWhitespace)
        if (typed.isEmpty() || typed == old || typed.plain() == whole.plain()) return ""
        val now = "The field now says \"${Prompt.quote(if (typed.length > LABEL_IN_SIGHT) "…" + typed.takeLast(LABEL_IN_SIGHT) else typed)}\"."
        return if (whole.startsWith(typed)) " But only part of it fitted. $now" else " $now"
    }

    /** Many games don't describe their fields, and a browser may not know its page. The keyboard still has a line to the field. */
    private fun typeBlindly(action: AgentAction, text: String, append: Boolean, seen: Observation): String {
        val target = service.keyboardTarget() ?: return "No text field is active. Tap the field first, then type."
        breakOffIfOver()
        if (service.isOwnersScreen()) return handOff(OWNERS_PROMPT)
        if (target.packageName != seen.content.app) return CHANGED
        if (isSecret(target)) return handOff(SECRET_FIELD)
        val old = service.textAtKeyboard()
        val whole = (if (append) old else "") + text
        if (Risk.hasCardNumber(whole)) return handOff(CARD_NUMBER)
        if (config.confirmRisky) {
            val site = if (service.isBrowser(target.packageName)) addressBar(seen.content)?.let(Risk::siteName) else null
            val facts = listOfNotNull(
                "“$whole”",
                "It replaces “$old”.".takeIf { !append && old.isNotEmpty() },
                site?.let { "The page that is open is on $it." },
                HIDDEN_FIELD,
            )
            if (!approve(if (action.submits()) "Type this and press Enter" else "Type this", facts.joinToString("\n\n"), action.thought)) return REFUSED
            val now = service.keyboardTarget()
            if (service.isOwnersScreen() || now?.packageName != target.packageName || now?.fieldId != target.fieldId || isSecret(now)) return CHANGED
        }
        if (!service.typeAsKeyboard(text, append)) return "This field didn't accept the text."
        ownTexts += whole
        hint = UNSEEN
        if (!action.submits()) return "Typed."
        breakOffIfOver()
        return if (service.submitAsKeyboard()) "Typed and pressed Enter." else "Typed, but this field has no enter key. Tap the button for it instead."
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
        val accepted = ask(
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

        fun length(area: Rect) = if (vertical) area.height() else area.width()
        val shortest = 2 * MIN_SWIPE_DP * service.resources.displayMetrics.density
        // Swiping over the keyboard would type, so keep above it.
        val screen = Rect(0, 0, seen.screenWidth, reader.keyboard()?.top ?: seen.screenHeight)
        // Swiping next to a menu or a dialog would close it.
        val window = if (element == null) service.rootInActiveWindow else ancestors(element.node).lastOrNull() ?: element.node
        val visible = window?.takeIf { it.packageName != service.packageName }
            ?.let { root -> Rect().also(root::getBoundsInScreen) }
            ?.takeIf { it.intersect(screen) && length(it) >= shortest } ?: screen
        // The model may name the list or just something in it. Either way, scroll the list. A small one, such as a wheel to
        // choose the hour with, is meant only if it is named itself.
        fun isMeant(node: AccessibilityNodeInfo, place: Rect) = length(place) >= length(visible) / 3 ||
            (node == element?.node && length(place) >= shortest && (!vertical || movesSideways(node) != true))
        val list = generateSequence(element?.node) { it.parent }
            .filter { it.isScrollable && (vertical || movesSideways(it) != false) }
            .map { node -> node to Rect().also(node::getBoundsInScreen) }
            .firstOrNull { (node, place) -> place.intersect(visible) && isMeant(node, place) }
        val area = list?.second ?: visible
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
        fun move() = when (direction) {
            "down" -> service.swipe(x(0.5), y(0.75), x(0.5), y(0.28))
            "up" -> service.swipe(x(0.5), y(0.28), x(0.5), y(0.75))
            "right" -> service.swipe(x(0.82), across, x(0.18), across)
            else -> service.swipe(x(0.18), across, x(0.82), across)
        }
        val wanted = Untrusted.oneLine(action.text("until"))
        // Swiping sideways over and over is safe only in something that moves that way. Elsewhere it may turn pages or archive rows.
        val goesOn = vertical || (list != null && movesSideways(list.first) == true)
        if (goesOn && wanted.isNotEmpty()) return scrollUntil(wanted, seen, ::move)
        if (!move()) return NOT_SCROLLED
        if (wanted.isNotEmpty()) return "Scrolled once. $ONLY_IN_ROWS"
        if (vertical && scrolls >= MANY_SCROLLS) hint = "To find something further on, add \"until\" with a word from it, and the scrolling goes on by itself."
        return "Scrolled."
    }

    /** Goes through a long list without asking the model after every half page. If [wanted] is in sight already, it looks for the next one. */
    private fun scrollUntil(wanted: String, seen: Observation, move: () -> Boolean): String {
        seen.content.unlisted.find { it.label.contains(wanted, ignoreCase = true) }?.let {
            val (x, y) = Prompt.toModel(it.bounds.centerX(), it.bounds.centerY(), seen, config.coords)
            return "Not scrolled, because “$wanted” is on the screen already, at ($x, $y). The list had no room for it, so use these coordinates."
        }
        val lookout = Lookout(wanted, seen.content.elements.map { it.label })
        val again = if (lookout.isInSight) " again" else ""
        fun placesIn(screen: ScreenContent) = screen.elements.map { it.label to it.bounds }
        var before = emptyList<Pair<String, Rect>>()
        var still = 0
        for (times in 1..MAX_SCROLLS) {
            val scrolled = if (times == 1) "Scrolled once" else "Scrolled $times times"
            val began = SystemClock.uptimeMillis()
            if (!move()) return NOT_SCROLLED
            service.waitUntilSettled(began)
            breakOffIfOver()
            if (service.ownAppInFront() || service.screenIsHidden() || service.isOwnersScreen()) return "Scrolled, until something else opened."
            val screen = reader.read(seen.screenWidth, seen.screenHeight)
            // Without this, a page that can't be read would look like one that has come to its end.
            if (service.isBrowser(screen.app) && isPageMissing(screen, seen.screenHeight)) return "$scrolled. $NO_SEARCH"
            val now = placesIn(screen)
            if (lookout.comesUp(now.map { (label, _) -> label })) return "$scrolled. “$wanted” came up$again."
            // Many lists load more only once their end is in sight.
            still = if (now == before) still + 1 else 0
            if (still == 2) return if (now == placesIn(seen.content)) "$scrolled. $NOTHING_MOVED" else "Scrolled to the end. “$wanted” didn't come up$again."
            before = now
        }
        return "Scrolled $MAX_SCROLLS times, and “$wanted” hasn't come up$again yet. There may be more."
    }

    private fun swipe(action: AgentAction, seen: Observation, approval: Approval?): String {
        if (action.point("x1", "y1") == null || action.point("x2", "y2") == null) return "A swipe needs x1, y1, x2 and y2."
        val (x1, y1) = startOf(action, seen) ?: return "The start is outside the screen."
        val (x2, y2) = endOf(action, seen) ?: return "The end is outside the screen."
        if (reader.keyboard()?.contains(x1, y1) == true) return "Don't swipe on the keyboard. Use \"type\", or \"back\" to close it."
        val now = freshScreen(seen)
        fun needsApproval(element: UiElement) = mustAskAbout(element) && pressesOrSlides(action, element, seen)
        if (approval != null || isDrag(action)) {
            val element = seen.content.at(x1, y1)?.let { locate(it, now) ?: return CHANGED }
            if (element?.bounds?.contains(x1, y1) == false) return CHANGED
            checkStillFine(x1, y1, element, now, seen, approval, ::needsApproval)
        }
        if (droppedOn(action, seen, now).any { approval?.covers(it) != true }) return CHANGED
        if (approval == null) {
            val risky = now.hits(x1, y1, now.at(x1, y1)).any(::needsApproval)
            if (risky || (config.confirmRisky && swipedRow(action, seen, now) != null)) return CHANGED
        }
        val done = if (isDrag(action)) service.drag(x1, y1, x2, y2) else service.swipe(x1, y1, x2, y2)
        return if (!done) "Android cancelled the swipe." else if (isDrag(action)) "Held and dragged." else "Swiped."
    }

    private fun global(action: Int): String =
        if (service.performGlobalAction(action)) "Done." else "Android didn't allow that."

    // --- Describing ---

    private fun targetOf(action: AgentAction, seen: Observation): UiElement? {
        action.element?.let { return seen.content.find(it) }
        val (x, y) = action.point()?.let { Prompt.toScreen(it, seen, config.coords) } ?: return null
        if (seen.content.keyboard?.contains(x, y) == true) return null
        val reach = (NEAR_DP * service.resources.displayMetrics.density).toInt()
        return if (action.name in PRESSES) seen.content.near(x, y, reach) else seen.content.at(x, y)
    }

    private fun describe(action: AgentAction, seen: Observation): String {
        val target = targetOf(action, seen)?.let(::nameOf) ?: "the screen"
        return when (action.name) {
            "open_app" -> "Open ${shorten(Untrusted.oneLine(action.text("name")))}"
            "open_url" -> "Open ${Risk.siteName(action.webAddress() ?: action.text("url"))}"
            "tap" -> "Tap $target"
            "long_press" -> "Press and hold $target"
            "type" -> "Type “${shorten(action.typedText())}”" + if (action.submits()) " and press Enter" else ""
            "scroll" -> "Scroll ${shorten(Untrusted.oneLine(action.text("direction"))).ifEmpty { "down" }}" +
                shorten(Untrusted.oneLine(action.text("until"))).let { if (it.isEmpty()) "" else " to find “$it”" }
            "swipe" -> if (isDrag(action)) "Drag ${startOf(action, seen)?.let { (x, y) -> seen.content.at(x, y) }?.let(::nameOf) ?: "something"}" else if (isSideways(action)) "Swipe sideways" else "Swipe"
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

    /** Which one it was, when there are several of the same name. Otherwise nobody can tell later which ones have been done. */
    private fun placeOf(action: AgentAction, seen: Observation): String {
        val target = targetOf(action, seen)?.takeIf { action.name in PRESSES && !isUndescribed(it, seen) } ?: return ""
        if (seen.content.elements.none { it !== target && it.label == target.label }) return ""
        return seen.content.beside(target).let { if (it.isEmpty()) "" else ", next to “${shorten(it)}”" }
    }

    private fun nameOf(element: UiElement): String {
        val name = if (element.kind == ScreenReader.FIELD) element.name.removePrefix("hint: ") else element.name // Which is there for the model.
        return if (name.isEmpty()) "something without a name" else "“${shorten(name)}”"
    }

    private fun isSideways(action: AgentAction): Boolean {
        val (x1, y1) = action.point("x1", "y1") ?: return false
        val (x2, y2) = action.point("x2", "y2") ?: return false
        return abs(x2 - x1) > abs(y2 - y1)
    }

    private fun shorten(text: String, longest: Int = SHORT_LABEL) = if (text.length > longest) text.take(longest) + "…" else text

    companion object {
        private val ONE_AT_A_TIME = Semaphore(1)

        /** In a row. Services paid for by advertising now and then answer with nothing but an advert. */
        private const val MAX_BAD_REPLIES = 6

        private const val SLOW_SECONDS = 20L
        private const val MAX_WAIT_S = 300.0

        /** From which time on within so many steps the model is told that it is opening an address again. */
        private const val REOPENED = 3
        private const val LATELY = 25

        /** A clock that ticks doesn't make it a different screen. */
        private val CLOCK = Regex("\\d{1,2}:\\d{2}(:\\d{2})?")
        private const val THUMB = 32

        private const val LOOKS_THE_SAME = "The screen looks the same as before."
        private const val WAS_TAKEN = "But the app did take the press, so it has most likely worked without a sign. Don't press it again to make sure: it would count twice."
        private const val MAY_HAVE_WORKED = "The press may still have worked: some buttons give no sign. Don't repeat it if twice could be wrong, as with adding or sending."

        /** Into how many places the width of the screen is divided, for telling whether a step goes to the same one again. */
        private const val PLACES_ACROSS = 20
        private const val SHORT_LABEL = 40
        private const val MAX_CODES = 200
        private const val LONG_TEXT = 100
        private const val MIN_SWIPE_DP = 48
        private const val BUTTON_REACH_DP = 16
        private const val MAX_SCROLLS = 30

        /** How far a press may miss a button. */
        private const val NEAR_DP = 8
        private const val MAX_CHECKS = 2
        private const val CHECK_FIRST = "Noted. This is the last look before it ends, not a sign that something is wrong, so don't do steps again that only lack a " +
            "confirmation. Compare each part of the task with the results of your steps and with this screen. Only if a part was left out or cut short, " +
            "or there is an error message, put that right. Else use \"done\" again with the full result for the owner, and say plainly if something " +
            "isn't as they asked or wasn't confirmed."
        private const val MANY_SCROLLS = 3
        private const val ONLY_IN_ROWS = "Sideways, \"until\" works only with the \"element\" number of a scroll area that can scroll that way."
        private const val NOT_SCROLLED = "Android cancelled the scroll."
        private const val NOTHING_MOVED = "Nothing in the list of elements has moved. This is the end, or the app doesn't say what is in this part. Look at the screenshot, and if there is more, scroll without \"until\"."
        private const val NO_SEARCH = "\"until\" doesn't work here, because the browser doesn't say what is on this page. Scroll without it, and look at the screenshots."
        private const val ONLY_IN_PICTURE = "If what you mean is in the screenshot but not in the list, leave out \"element\" and give its \"x\" and \"y\"."
        private const val LOAD_AGAIN = "If parts of this page keep missing from the list, loading the page again usually brings them back, but clears what was typed into it."
        private const val UNSEEN = "The app doesn't describe this field, so check in the screenshot that the text is in the right place."
        private const val NOT_SEEN = "Android doesn't see the new text in the field. Check in the screenshot whether it is there."
        private val PRESSES = setOf("tap", "long_press", "type")
        private val TOGGLES = setOf("button", "switch", "checkbox", "icon")
        private val NOT_PRESSED = setOf("scroll area", "image", ScreenReader.PAGE, ScreenReader.TEXT)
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
        private const val HIDDEN_FIELD = "The app doesn’t say which field this goes into, so Vector can’t check it. Look at the screen: the text goes where the cursor is."
        private const val NOT_NAMED = "You didn’t name this site in your task."
        private const val NOT_DESCRIBED = "The app doesn’t say what is there, so Vector can’t check it. If you allow this, " +
            "Vector won’t ask again about such places in this app during this task."
        private const val PAGE_WARNING = "A web page can read what is typed into it at once, even if nothing is sent. " +
            "If you allow this, Vector won’t ask again before typing there during this task."
        private const val OWN_JUDGEMENT = "Go along with this only if it fits what you asked for."
        private const val NEVER_TELL = "Type a password or a code only into the app or site that it belongs to. Whoever asks for one in a chat, a mail or a call wants to get into your account."
        private const val CHECK_RESULT = "Vector came across text that reads like orders to an AI during this task. Check that the result is right."
        private const val REFUSED = "The owner said no to this step. Don't try it again; find another way or finish."
        private const val REFUSED_BEFORE = "The owner has already said no to this on this screen, so they weren't asked again. Do something else, or finish."
        val STOPPED = Outcome(RunLog.State.STOPPED, "You stopped this task.")
        val NEW_SETTINGS = Outcome(RunLog.State.STOPPED, "You changed the settings, so this task stopped. Start it again to use them.")
        val NO_CARD = Outcome(
            RunLog.State.FAILED,
            "Android doesn’t let Vector show its card, and without it you couldn’t stop a task. Switch Vector off and on again in Android’s accessibility settings.",
        )
    }
}
