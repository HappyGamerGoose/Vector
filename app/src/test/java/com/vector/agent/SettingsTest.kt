package com.vector.agent

import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsTest {
    @Test fun removesInvisibleCharactersFromPastedKeys() {
        assertEquals("sk-abc123", Settings.cleanKey(" sk-abc\n123\t"))
        assertEquals("sk-abc123", Settings.cleanKey("\uFEFFsk-\u200Babc\u00A0123\u2060"))
        assertEquals("", Settings.cleanKey(" \n"))
    }
}
