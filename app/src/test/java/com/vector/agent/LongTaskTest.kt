package com.vector.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LongTaskTest {
    private fun step(n: Int, result: String = "Tapped.", keep: Boolean = false) =
        Turn("""{"thought":"Price $n","action":"tap","element":$n}""", "Tap “Item $n”. Price $n", result, keep)

    @Test fun aLongTaskDoesNotMakeThePromptGrowForEver() {
        val history = History()
        val sizes = (1..2_000).map { history.add(step(it)); history.toString().length }
        assertTrue("${sizes.max()}", sizes.max() < 15_000)
        assertTrue(sizes.takeLast(500).max() <= sizes.take(500).max() + 500)
        assertTrue(history.toString().contains("\n2000. {"))
        assertEquals("Tapped.", history.last?.result)
    }

    @Test fun theLatestStepsStayInFullAndOlderOnesGetALine() {
        val history = History()
        (1..40).forEach { history.add(step(it)) }
        val text = history.toString()
        assertTrue(text, text.contains("\n1. Tap “Item 1”. Price 1 → Tapped.\n"))
        assertTrue(text, text.contains("40. {\"thought\":\"Price 40\""))
        val numbers = Regex("^(\\d+)\\. ", RegexOption.MULTILINE).findAll(text).map { it.groupValues[1].toInt() }.toList()
        assertEquals((1..40).toList(), numbers)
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

    @Test fun warnsBeforeShorteningAndNotOtherwise() {
        val history = History()
        (1..10).forEach { history.add(step(it)) }
        assertFalse(history.toString().contains("about to be shortened"))
        (11..30).forEach { history.add(step(it)) }
        assertTrue(history.toString().contains("about to be shortened"))
        history.add(step(31))
        assertFalse(history.toString().contains("about to be shortened"))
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
        assertTrue(history.toString().contains("200. {"))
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
        assertEquals(1, loops.count("menu", "tap A"))
        assertEquals(1, loops.count("page", "back"))
        assertEquals(2, loops.count("menu", "tap A"))
        assertEquals(2, loops.count("page", "back"))
        assertEquals(1, loops.count("menu", "tap B"))
        assertEquals(3, loops.count("menu", "tap A"))
        loops.clear()
        assertEquals(1, loops.count("menu", "tap A"))
    }

    @Test fun scrollingThroughALongListOrWatchingForSomethingIsNotALoop() {
        val loops = LoopCheck<String> { a, b -> a == b }
        (1..500).forEach { assertEquals(1, loops.count("list at $it", "scroll down")) }
        (1..500).forEach {
            assertEquals(1, loops.count("no tickets yet", "wait", isWait = true))
            assertEquals(1, loops.count("no tickets yet", "tap Refresh"))
        }
    }

    @Test fun notesAreReadFromTheReplyAndNotRepeatedInTheSteps() {
        val action = AgentAction.parse("""{"thought":"t","action":"tap","element":3,"notes":"milk bought"}""")
        assertEquals("milk bought", action.notes)
        assertFalse(action.toJson().contains("milk"))
        val again = AgentAction.parse("""{"action":"tap","notes":"other","element":4,"thought":"again"}""")
        assertEquals(action.essence(), again.essence())
    }
}
