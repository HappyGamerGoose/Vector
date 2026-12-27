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
}
