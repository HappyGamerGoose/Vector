package com.vector.agent

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PageWatchTest {
    private val watch = PageWatch<String> { a, b -> a == b }
    private val inbox = listOf("Inbox", "Mail from Ada", "Delete")
    private val mail = listOf("Mail from Ada", "Pay")

    @Test fun noticesTheOldPageAfterGoingBack() {
        assertFalse(watch.isOutdated(inbox, "a.test/inbox", "picture of the inbox"))
        assertFalse(watch.isOutdated(mail, "a.test/mail", "picture of the mail"))
        assertTrue(watch.isOutdated(mail, "a.test/inbox", "picture of the inbox"))
        assertTrue(watch.isStillOutdated(mail))
        assertTrue("also the next time", watch.isOutdated(mail, "a.test/inbox", "picture of the inbox, scrolled"))
        assertFalse("once it describes the new one", watch.isStillOutdated(inbox))
        assertFalse(watch.isOutdated(inbox, "a.test/inbox", "picture of the inbox"))
        assertFalse(watch.isStillOutdated(inbox))
    }

    @Test fun forwardToThePageItDescribesIsFine() {
        watch.isOutdated(mail, "a.test/mail", "picture of the mail")
        assertTrue(watch.isOutdated(mail, "a.test/inbox", "picture of the inbox"))
        assertFalse(watch.isOutdated(mail, "a.test/mail", "picture of the mail"))
    }

    @Test fun ordinaryChangesAreFine() {
        watch.isOutdated(inbox, "a.test/inbox", "one")
        assertFalse("something moves on the page", watch.isOutdated(inbox, "a.test/inbox", "two"))
        assertFalse("the page changes its own address", watch.isOutdated(inbox, "a.test/inbox?sort=new", "two"))
        assertFalse("the address bar is out of sight", watch.isOutdated(inbox, null, "three"))
        assertFalse("and back", watch.isOutdated(inbox, "a.test/inbox?sort=new", "four"))
        assertFalse("a tab without a page", watch.isOutdated(emptyList(), "b.test", "five"))
    }

    @Test
    fun `scrolling finds the next one, also if it has the same name`() {
        val next = Lookout("umbrella", listOf("Coat", "Umbrella", "Hat"))
        assertTrue(next.isInSight)
        assertFalse(next.comesUp(listOf("Umbrella", "Hat", "Scarf")))
        assertFalse(next.comesUp(listOf("Scarf", "Gloves")))
        assertTrue(next.comesUp(listOf("Gloves", "Umbrella")))
        assertTrue(Lookout("umbrella", listOf("Umbrella")).comesUp(listOf("Umbrella", "Umbrella stand")))
        val first = Lookout("umbrella", listOf("Coat"))
        assertFalse(first.isInSight)
        assertTrue(first.comesUp(listOf("Small umbrella, red")))
    }

    @Test
    fun `opening a page again says what was pressed there`() {
        val pressed = PagePresses()
        pressed.add("a.test/seats", "“C4”")
        pressed.add("a.test/seats", "“Hold seats”")
        pressed.add("", "“Elsewhere”")
        assertTrue("“C4”, “Hold seats”." in pressed.reminder("https://www.a.test/seats/#top"))
        assertTrue(pressed.reminder("a.test/seats").isNotEmpty())
        assertTrue(pressed.reminder("https://a.test/seats?day=2").isEmpty())
        assertTrue(pressed.reminder("https://b.test/seats").isEmpty())
        assertTrue(pressed.reminder("").isEmpty())
    }
}
