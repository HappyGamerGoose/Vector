package com.vector.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TwinsTest {
    private fun part(text: String, top: Int, bottom: Int, vararg path: Int) = Part(text, path.toList(), 0..100, top..bottom)

    private fun tell(target: Part, all: List<Part>, texts: List<Part>) = textsOf(target, all - target, texts).map { it.text }

    @Test fun `the container decides, not what is just above`() {
        // Each card has its buttons above the name.
        val buttons = listOf(part("Mute", 0, 40, 1, 2), part("Mute", 100, 140, 1, 3), part("Mute", 200, 240, 1, 4))
        val names = listOf(part("Ann", 50, 80, 1, 2), part("Ben", 150, 180, 1, 3), part("Cleo", 250, 280, 1, 4))
        assertEquals(listOf("Ann"), tell(buttons[0], buttons, names))
        assertEquals(listOf("Ben"), tell(buttons[1], buttons, names))
        assertEquals(listOf("Cleo"), tell(buttons[2], buttons, names))
    }

    @Test fun `without containers the line decides`() {
        val buttons = listOf(part("4", 0, 40, 1), part("4", 60, 100, 1))
        val rows = listOf(part("Row A", 10, 30, 1), part("Row B", 70, 90, 1))
        assertEquals(listOf("Row B"), tell(buttons[1], buttons, rows))
    }

    @Test fun `without lines the spacing decides, over all of them together`() {
        // Each button is 10 above its name and 30 below the one before. The last name is off the screen.
        val buttons = listOf(part("Mute", 100, 140, 1), part("Mute", 210, 250, 1), part("Mute", 320, 360, 1))
        val names = listOf(part("Team", 40, 70, 1), part("Ann", 150, 180, 1), part("Ben", 260, 290, 1))
        assertEquals(listOf("Ann"), tell(buttons[0], buttons, names))
        assertEquals(listOf("Ben"), tell(buttons[1], buttons, names))
        assertEquals("not Ben", emptyList<String>(), tell(buttons[2], buttons, names))
    }

    @Test fun `in columns only what is over or under it counts`() {
        fun at(text: String, x: Int, top: Int) = Part(text, listOf(1), x..x + 90, top..top + 30)
        val buttons = listOf(at("Buy", 0, 40), at("Buy", 200, 40), at("Buy", 0, 140), at("Buy", 200, 140))
        val goods = listOf(at("Mug", 0, 5), at("Jug", 200, 5), at("Cup", 0, 105), at("Pan", 200, 105))
        assertEquals(listOf("Mug", "Jug", "Cup", "Pan"), buttons.flatMap { tell(it, buttons, goods) })
    }

    @Test fun `says nothing where it can't be sure`() {
        val even = listOf(part("Mute", 0, 40, 1), part("Mute", 100, 140, 1))
        val names = listOf(part("Ann", 50, 90, 1), part("Ben", 150, 190, 1))
        assertEquals(emptyList<String>(), tell(even[1], even, names))
    }

    @Test fun `a shorter path isn't in a longer one`() {
        assertTrue(part("", 0, 1, 1, 2, 3).isIn(listOf(1, 2)))
        assertFalse(part("", 0, 1, 1).isIn(listOf(1, 2)))
        assertFalse(part("", 0, 1, 1, 3).isIn(listOf(1, 2)))
    }

    @Test fun `points out what a step brought up`() {
        val page = listOf("Market", "Lemon", "Leek", "+", "Review order")
        assertEquals(listOf("Total: €5.50"), appeared(page, page + "Total: €5.50"))
        assertEquals(emptyList<String>(), appeared(page, page))
        assertEquals("another page", emptyList<String>(), appeared(page, listOf("Basket", "Pay", "Market")))
        assertEquals("plain to see", emptyList<String>(), appeared(page, page + listOf("a", "b", "c", "d", "e")))
    }

    @Test fun `only results that say more than that are worth showing`() {
        assertTrue(History.isRoutine("Tapped."))
        assertFalse(History.isRoutine("Typed. But only part of it fitted. The field now says \"Bartholomew \"."))
    }
}
