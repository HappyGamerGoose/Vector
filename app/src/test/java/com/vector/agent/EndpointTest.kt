package com.vector.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EndpointTest {
    private fun url(input: String, forced: ApiFormat? = null) = Endpoint.resolve(input, forced)?.url

    @Test fun completesBaseAddresses() {
        assertEquals("https://api.openai.com/v1/chat/completions", url("https://api.openai.com/v1"))
        assertEquals("https://api.openai.com/v1/chat/completions", url(" https://api.openai.com/ "))
        assertEquals("https://openrouter.ai/api/v1/chat/completions", url("https://openrouter.ai/api/v1/"))
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions",
            url("https://generativelanguage.googleapis.com/v1beta/openai"),
        )
    }

    @Test fun keepsFullAddressesAndQueries() {
        assertEquals("https://x.test/v1/chat/completions?api-version=1", url("https://x.test/v1/chat/completions?api-version=1"))
    }

    @Test fun keepsEscapesInPaths() {
        assertEquals("https://x.test/a%20b/chat/completions", url("https://x.test/a%20b"))
    }

    @Test fun recognisesAnthropic() {
        assertEquals("https://api.anthropic.com/v1/messages", url("https://api.anthropic.com"))
        assertEquals("https://api.anthropic.com/v1/messages", url("https://api.anthropic.com/v1"))
        assertEquals("https://proxy.test/anthropic/v1/messages", url("https://proxy.test/anthropic", ApiFormat.ANTHROPIC))
        assertEquals(ApiFormat.ANTHROPIC, Endpoint.resolve("https://proxy.test/v1/messages")!!.format)
    }

    @Test fun addsSchemeByNetwork() {
        assertEquals("http://192.168.1.20:11434/v1/chat/completions", url("192.168.1.20:11434"))
        assertEquals("https://api.example.com/v1/chat/completions", url("api.example.com/v1"))
    }

    @Test fun flagsUnencryptedPublicAddresses() {
        assertTrue(Endpoint.resolve("http://api.example.com/v1")!!.exposed)
        assertFalse(Endpoint.resolve("http://10.0.2.2:8080/v1")!!.exposed)
        assertFalse(Endpoint.resolve("http://172.20.0.4/v1")!!.exposed)
        assertTrue(Endpoint.resolve("http://172.40.0.4/v1")!!.exposed)
    }

    @Test fun rejectsNonsense() {
        assertNull(url(""))
        assertNull(url("not a url"))
        assertNull(url("ftp://example.com"))
        assertNull(url("http://127.0.0.1:99999"))
        assertNull(url("https://user:secret@example.com/v1"))
        assertNull(url("https://example.com@evil.test/v1"))
    }
}
