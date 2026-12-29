package com.vector.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppMatchTest {
    private val labels = listOf("Maps", "Messages", "Google", "Google Play Music", "Photos", "YouTube", "YouTube Music", "X", "Clock")

    @Test fun findsAppsByExactName() {
        assertEquals(listOf("YouTube"), AppMatch.find("youtube", labels))
        assertEquals(listOf("X"), AppMatch.find("X", labels))
        assertEquals(listOf("Google"), AppMatch.find("Google", labels))
    }

    @Test fun findsGoogleAppsWithTheCompanyName() {
        assertEquals(listOf("Maps"), AppMatch.find("Google Maps", labels))
        assertEquals(listOf("Photos"), AppMatch.find("google photos", labels))
    }

    @Test fun listsEveryAppThatCouldBeMeant() {
        assertEquals(listOf("Google Play Music", "YouTube Music"), AppMatch.find("Music", labels))
    }

    @Test fun listsAppsThatShareAName() {
        assertEquals(listOf("Messages", "Messages"), AppMatch.find("messages", labels + "Messages"))
    }

    @Test fun takesOnlyWholeWordsForTheNameOfAnApp() {
        assertEquals(emptyList<String>(), AppMatch.find("PhonePe", labels + "Phone"))
        assertEquals(listOf("Clock"), AppMatch.find("the Clock app", labels))
        assertEquals(listOf("YouTube Music"), AppMatch.find("You Tube Music", labels))
        assertEquals(listOf("Gmail"), AppMatch.find("Mail", labels + "Gmail"))
        assertEquals(listOf("支付宝"), AppMatch.find("支付宝应用", labels + "支付宝"))
        assertEquals(emptyList<String>(), AppMatch.find("Google", listOf("…", "Maps")))
    }

    @Test fun doesNotGuessFromVeryShortNames() {
        assertEquals(emptyList<String>(), AppMatch.find("Netflix", labels))
        assertEquals(emptyList<String>(), AppMatch.find("lo", labels))
        assertEquals(emptyList<String>(), AppMatch.find(" - ", labels))
    }

    @Test
    fun `knows whether a field has taken the text`() {
        assertTrue(AppMatch.holds("+49 (151) 234-56", "+4915123456"))
        assertFalse(AppMatch.holds("", "hello"))
        assertFalse(AppMatch.holds(null, "hello"))
        assertTrue(AppMatch.holds("old", ""))
        assertFalse(AppMatch.holds("old text", "🎉!!"))
        assertTrue(AppMatch.holds("🎉!!", " 🎉!!"))
    }
}
