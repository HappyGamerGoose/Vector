package com.vector.agent

import org.junit.Assert.assertEquals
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

    @Test fun doesNotGuessFromVeryShortNames() {
        assertEquals(emptyList<String>(), AppMatch.find("Netflix", labels))
        assertEquals(emptyList<String>(), AppMatch.find("lo", labels))
        assertEquals(emptyList<String>(), AppMatch.find(" - ", labels))
    }
}
