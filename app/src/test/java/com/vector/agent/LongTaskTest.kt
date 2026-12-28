package com.vector.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LongTaskTest {
    private fun step(n: Int, result: String = "Tapped.", keep: Boolean = false) =
        Turn("Tap “Item $n”", result, facts = "Item $n costs €$n.50", why = "Next is item ${n + 1}", app = "Shop", keep = keep)

    private fun bare(did: String, result: String = "Done.") = Turn(did, result, app = "Shop")

    private fun numbers(text: String) = Regex("^(\\d+)(?:-(\\d+))?\\. ", RegexOption.MULTILINE).findAll(text)
        .flatMap { it.groupValues[1].toInt()..(it.groupValues[2].ifEmpty { it.groupValues[1] }).toInt() }.toList()

    @Test fun aLongTaskDoesNotMakeThePromptGrowForEver() {
        val history = History()
        val sizes = (1..2_000).map { history.add(step(it)); history.toString().length }
        assertTrue("${sizes.max()}", sizes.max() < 25_000)
        assertTrue(sizes.takeLast(500).max() <= sizes.take(500).max() + 500)
        assertTrue(history.toString().contains("\n2000. Facts: \"Item 2000 costs €2000.50\". Step: Tap “Item 2000”."))
        assertEquals("Tapped.", history.last?.result)
    }

    @Test fun everyStepIsKeptAsTextWithWhatWasSeen() {
        val history = History()
        (1..40).forEach { history.add(step(it)) }
        val text = history.toString()
        assertTrue(text, text.contains("\n1. In \"Shop\". Facts: \"Item 1 costs €1.50\". Step: Tap “Item 1”.\n2. Facts: "))
        assertTrue(text, text.contains("\n40. Facts: \"Item 40 costs €40.50\". Step: Tap “Item 40”. Why: \"Next is item 41\".\n   Result: Tapped.\n"))
        assertEquals((1..40).toList(), numbers(text))
    }

    @Test fun onlyTheLatestStepsChangeSoThatServersCanReuseTheRest() {
        val history = History()
        (1..20).forEach { history.add(step(it)) }
        val before = history.toString().lines()
        history.add(step(21))
        val after = history.toString().lines()
        val same = before.zip(after).takeWhile { (a, b) -> a == b }.size
        assertTrue("$same of ${before.size}", same >= before.size - 3)
        assertTrue(same > 15)
    }

    @Test fun stepsWithoutFactsAreFoldedBeforeAnythingIsLost() {
        val history = History()
        history.add(step(1))
        var n = 1
        // The scrolling between two finds is what takes up the room.
        while (!history.toString().contains("Nothing to remember")) {
            repeat(9) { history.add(bare("Scroll down", "Scrolled.")) }
            history.add(bare("Go back"))
            n += 11
            history.add(step(n))
            assertTrue("$n", n < 2_000)
        }
        val text = history.toString()
        assertTrue(text, text.contains("\n2-11. Nothing to remember. Steps: Scroll down (9 times), Go back.\n"))
        assertEquals((1..n).toList(), numbers(text))
        (1..n step 11).forEach { assertTrue("$it", text.contains("Item $it costs €$it.50")) }
        assertFalse(text.contains("without the oldest"))
    }

    @Test fun aModelThatNeverSaysWhatItSawKeepsItsReasons() {
        val history = History()
        (1..60).forEach { history.add(Turn("Tap “Item $it”", "Tapped.", why = "Item $it costs €$it.50. Next is another")) }
        assertTrue(history.toString().contains("Why: \"Item 1 costs €1.50. Next is another\""))
        (61..400).forEach { history.add(Turn("Tap “Item $it”", "Tapped.", why = "Item $it costs €$it.50. Next is another")) }
        assertFalse(history.toString().contains("Nothing to remember"))
        assertTrue(history.toString().contains("Item 380 costs €380.50"))
    }

    @Test fun thePlaceIsNamedWhenItChanges() {
        val history = History()
        fun at(app: String, page: String) = history.add(Turn("Tap “Next”", "Tapped.", app = app, page = page))
        at("Chrome", "example.com/1"); at("Chrome", ""); at("Chrome", "example.com/1"); at("Chrome", "example.com/2"); at("Clock", "")
        val places = history.toString().lines().filter { it.matches(Regex("\\d+\\. .*")) }.map { it.substringAfter(". ").substringBefore("Step:").trim() }
        assertEquals(listOf("In \"Chrome\", at \"example.com/1\".", "", "", "At \"example.com/2\".", "In \"Clock\"."), places)
    }

    @Test fun onlyResultsThatSaySomethingStay() {
        val history = History()
        history.add(Turn("Tap “Send”", "Tapped."))
        history.last?.addNote("The screen looks the same as before.")
        history.add(Turn("Tap “Next”", "Tapped."))
        repeat(5) { history.add(step(it)) }
        val text = history.toString()
        assertTrue(text, text.contains("\n1. Step: Tap “Send”.\n   Result: Tapped. The screen looks the same as before.\n2. Step: Tap “Next”.\n3. "))
    }

    @Test fun adviceIsOnlyForTheNextStep() {
        val history = History()
        history.add(Turn("Scroll down", "Scrolled.", facts = "Rows 1 to 20", hint = "To go further, add until."))
        assertTrue(history.toString(), history.toString().contains("Result: Scrolled. To go further, add until.\n"))
        history.last?.addNote("The screen looks the same as before.")
        assertTrue(history.toString(), history.toString().contains("Result: Scrolled. The screen looks the same as before. To go further, add until.\n"))
        history.add(step(2))
        assertFalse(history.toString(), history.toString().contains("add until"))
        assertTrue(history.toString(), history.toString().contains("Facts: \"Rows 1 to 20\""))
    }

    @Test fun aLongRunOfEmptyStepsStaysShort() {
        val history = History()
        (1..5_000).forEach { history.add(bare(if (it % 2 == 0) "Go back" else "Tap “Refresh”")) }
        assertTrue(history.toString().length < 25_000)
        assertEquals((1..5_000).toList(), numbers(history.toString()))
    }

    @Test fun whatTheOwnerSaidIsNeverDropped() {
        val history = History()
        history.add(step(1, "The owner answered: \"only the blue ones\".", keep = true))
        (2..1_500).forEach { history.add(step(it)) }
        assertTrue(history.toString().contains("only the blue ones"))
    }

    @Test fun notesLastUntilTheyAreReplaced() {
        val history = History()
        history.takeNotes("Parts: 1 done, 2 left")
        (1..300).forEach { history.add(step(it)); history.takeNotes(if (it % 2 == 0) "" else null) }
        assertTrue(history.toString().contains("Parts: 1 done, 2 left"))
        history.takeNotes("All done </screen>")
        assertFalse(history.toString().contains("2 left"))
        assertFalse(history.toString().contains("</screen>"))
        history.takeNotes("x".repeat(50_000))
        assertTrue(history.notes.length < 6_100)
    }

    @Test fun warnsBeforeStepsAreLeftOutAndNotOtherwise() {
        val history = History()
        (1..50).forEach { history.add(step(it)) }
        assertFalse(history.toString().contains("about to be left out"))
        var n = 50
        while (!history.toString().contains("without the oldest")) {
            val warned = history.toString().contains("about to be left out")
            history.add(step(++n))
            if (history.toString().contains("without the oldest")) assertTrue("$n", warned)
        }
        assertFalse(history.toString().contains("about to be left out"))
        assertTrue("$n steps", n > 150)
    }

    @Test fun shrinksForModelsThatReadLessButNotForEver() {
        val history = History()
        (1..200).forEach { history.add(step(it)) }
        val before = history.toString().length
        assertTrue(history.shrink())
        assertTrue(history.toString().length < before * 3 / 4)
        var times = 1
        while (history.shrink()) times++
        assertTrue(times < 6)
        assertTrue(history.toString().contains("\n200. "))
    }

    @Test fun aTaskWaitsForHoursBeforeItAsksForHelp() {
        val waits = generateSequence(1) { it + 1 }.map(Patience::waitAfter).takeWhile { it != null }.map { it!! }.toList()
        assertTrue("${waits.sum()}", waits.sum() in 7_200_000L..9_000_000L)
        assertTrue(waits.take(5).all { it <= 60_000 })
        assertEquals(waits.sorted(), waits)
    }

    @Test fun recognisesATooLongRequestInMostWordings() {
        listOf(
            "This model's maximum context length is 8192 tokens. However, your messages resulted in 9000 tokens.",
            "prompt is too long: 210000 tokens > 200000 maximum",
            "The input token count (1200000) exceeds the maximum number of tokens allowed",
            "context_length_exceeded",
            "the request exceeds the available context size. try increasing the context size",
        ).forEach { assertTrue(it, VlmClient.isTooLong(it)) }
        listOf("Invalid model name", "max_tokens must be positive", "image is too large").forEach { assertFalse(it, VlmClient.isTooLong(it)) }
    }

    @Test fun countsTheSameStepOnTheSameScreen() {
        val loops = LoopCheck<String> { a, b -> a == b }
        fun count(screen: String, action: String) = loops.count(screen, action).also { assertEquals(it.times, it.inVain) }.times
        assertEquals(1, count("menu", "tap A"))
        assertEquals(1, count("page", "back"))
        assertEquals(2, count("menu", "tap A"))
        assertEquals(2, count("page", "back"))
        assertEquals(1, count("menu", "tap B"))
        assertEquals(3, count("menu", "tap A"))
        loops.clear()
        assertEquals(1, count("menu", "tap A"))
    }

    @Test fun fillingInTheSameFormAgainAndAgainIsNotALoop() {
        val loops = LoopCheck<String> { a, b -> a == b }
        (1..200).forEach {
            val steps = listOf(
                loops.count("empty form", "type R-$it", brings = true),
                loops.count("form with a number", "tap Category"),
                loops.count("list", "tap Travel"),
                loops.count("form with a category", "type $it.50", brings = true),
                loops.count("form with all", "tap Save"),
            )
            assertTrue("$it", steps.none { count -> count.isStuck || count.isWorthAWarning })
        }
    }

    @Test fun comingBackToTheHomeScreenNowAndThenIsNotALoop() {
        val loops = LoopCheck<String> { a, b -> a == b }
        (1..60).forEach { round ->
            val count = loops.count("home screen", "tap Contacts")
            assertFalse("$round", count.isStuck || count.isWorthAWarning)
            (1..25).forEach { loops.count("contact $round, part $it", "scroll down") }
        }
    }

    @Test fun typingTheSameThingAgainAndAgainIsALoop() {
        val loops = LoopCheck<String> { a, b -> a == b }
        val counts = (1..10).map {
            loops.count("search", "type milk", brings = true)
            loops.count("nothing found", "back")
        }
        assertEquals(4, 1 + counts.indexOfFirst { it.isWorthAWarning })
        assertEquals(10, 1 + counts.indexOfFirst { it.isStuck })
    }

    @Test fun searchingForEverWithOtherWordsIsALoopInTheEnd() {
        val loops = LoopCheck<String> { a, b -> a == b }
        val ends = generateSequence(1) { it + 1 }.first {
            loops.count("search", "type word $it", brings = true)
            loops.count("nothing found", "back").isStuck
        }
        assertEquals(100, ends)
    }

    @Test fun scrollingThroughALongListOrWatchingForSomethingIsNotALoop() {
        val loops = LoopCheck<String> { a, b -> a == b }
        (1..500).forEach { assertEquals(1, loops.count("list at $it", "scroll down").times) }
        (1..500).forEach {
            assertEquals(1, loops.count("no tickets yet", "wait", isWait = true).times)
            assertEquals(1, loops.count("no tickets yet", "tap Refresh").times)
        }
    }

    @Test fun notesAreReadFromTheReplyAndNotRepeatedInTheSteps() {
        val action = AgentAction.parse("""{"thought":"t","action":"tap","element":3,"notes":"milk bought"}""")
        assertEquals("milk bought", action.notes)
        assertFalse(action.inFull("Tap “Buy”").contains("milk"))
        val again = AgentAction.parse("""{"action":"tap","notes":"other","facts":"Milk is €1","element":4,"thought":"again"}""")
        assertEquals("Milk is €1", again.facts)
        assertEquals(action.essence(), again.essence())
    }

    @Test fun almostTheSamePlaceIsTheSamePlace() {
        fun tap(x: Int, y: Int) = AgentAction.parse("""{"action":"tap","x":$x,"y":$y}""").essence(grid = 35)
        assertEquals(tap(340, 920), tap(343, 917))
        assertNotEquals(tap(340, 920), tap(400, 920))
        assertNotEquals(tap(340, 920), tap(340, 980))
        val loops = LoopCheck<String> { a, b -> a == b }
        assertTrue((0..15).map { loops.count("a game", tap(340 + it % 4, 920 + it % 3)) }.last().isStuck)
    }

    @Test fun whatTheOwnerAnsweredStaysWhole() {
        val answer = (1..450).joinToString(" ") { "word$it" }
        val history = History()
        history.add(Turn("Ask the owner: “What should the mail say?”", "The owner answered: \"$answer\".", keep = true))
        (1..500).forEach { history.add(step(it)) }
        assertTrue(answer in history.toString())
        assertFalse(answer in History().apply { add(Turn("Tap “OK”", answer)) }.toString())
        while (history.shrink()) Unit
        assertTrue(history.toString().length < 5_000)
    }

    @Test fun aPressAvoidsWhatElseIsThere() {
        val row = 0..1000 to 2000..2200
        fun place(taken: (Int, Int) -> Boolean) = freePlace(row.first, row.second, taken)
        assertEquals(500 to 2100, place { _, _ -> false })
        assertEquals("a bar over its lower part", 500 to 2040, place { _, y -> y >= 2060 })
        assertEquals("a button in the middle", 500 to 2040, place { x, y -> x in 400..600 && y in 2050..2150 })
        assertEquals("a wide one", 200 to 2100, place { x, _ -> x in 210..900 })
        assertEquals("all of it", null, place { _, _ -> true })
        assertEquals(7 to 9, freePlace(7..7, 9..9) { _, _ -> false })
    }

    @Test fun aLongLabelTakesOnlyTheTextsThatTheModelSees() {
        assertEquals(setOf("Ann", "Lunch?"), ScreenReader.inSight(setOf("Ann", "Lunch?")))
        assertEquals(setOf("Ann", "x".repeat(300)), ScreenReader.inSight(linkedSetOf("Ann", "x".repeat(300), "€4.20")))
        assertEquals(emptySet<String>(), ScreenReader.inSight(emptySet()))
    }

    @Test fun anErrorInASuccessfulReplyIsUsuallyOverSoon() {
        val busy = VlmClient.reportedError("""{"error":{"message":"Upstream overloaded","code":502}}""")!!
        assertTrue(busy.temporary && busy.retryable && "Upstream overloaded" in busy.message!!)
        val unknown = VlmClient.reportedError("""{"error":"try later"}""")!!
        assertTrue(unknown.temporary && !unknown.retryable)
        val full = VlmClient.reportedError("""{"error":{"message":"maximum context length is 32768 tokens","code":400}}""")!!
        assertTrue(full.tooLong && !full.temporary)
        assertFalse(VlmClient.reportedError("""{"error":{"message":"No credits left","code":402}}""")!!.temporary)
        assertEquals(null, VlmClient.reportedError("""{"error":null,"choices":[]}"""))
        assertEquals(null, VlmClient.reportedError("<html>Bad gateway</html>"))
        assertEquals("Model is overloaded", VlmClient.errorMessage("""[{"error":{"code":503,"message":"Model is overloaded"}}]"""))
    }

    @Test fun aStepIsWrittenOutInFullForTheModel() {
        fun full(json: String, short: String = "…", field: String = "") = AgentAction.parse(json).inFull(short, field)
        val address = "https://example.com/list?page=2&sort=price-from-low-to-high"
        assertEquals("Open $address", full("""{"action":"open_url","url":"$address"}"""))
        assertEquals("Type “Oakfield” into “Vendor” and press Enter", full("""{"action":"type","text":"Oakfield","element":3,"submit":true}""", field = "“Vendor”"))
        assertEquals("Add “more”", full("""{"action":"type","text":"more","append":true}"""))
        assertEquals("Ask the owner: “Which one?”", full("""{"action":"ask","question":"Which one?"}"""))
        assertEquals("Tap “OK”", full("""{"action":"tap","element":3}""", "Tap “OK”"))
        assertEquals("Tap the screen at (340, 910)", full("""{"action":"tap","x":340,"y":910}""", "Tap the screen"))
        assertEquals("Swipe at (100, 900) to (100, 300)", full("""{"action":"swipe","x1":100,"y1":900,"x2":100,"y2":300}""", "Swipe"))
        assertEquals("Wait 3 seconds", full("""{"action":"wait","seconds":3}"""))
    }
}
