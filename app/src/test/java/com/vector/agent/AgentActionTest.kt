package com.vector.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentActionTest {
    @Test fun readsPlainJson() {
        val action = AgentAction.parse("""{"thought":"Open it","action":"tap","element":12,"risky":true}""")
        assertEquals("tap", action.name)
        assertEquals(12, action.element)
        assertEquals("Open it", action.thought)
        assertTrue(action.risky)
        assertNull(action.point())
    }

    @Test fun readsJsonInsideOtherText() {
        val action = AgentAction.parse("Sure {ok}. ```json\n{\"action\":\"type\",\"text\":\"a } \\\" {b\"}\n``` done")
        assertEquals("type", action.name)
        assertEquals("a } \" {b", action.text("text"))
    }

    @Test fun skipsReasoning() {
        assertEquals("home", AgentAction.parse("<think>{\"action\":\"back\"}</think>{\"action\":\"home\"}").name)
    }

    @Test fun skipsReasoningWithoutAnOpeningTag() {
        assertEquals("home", AgentAction.parse("Maybe {\"action\":\"back\"}?</think>\n{\"action\":\"home\"}").name)
    }

    @Test fun understandsOtherWaysToSayRisky() {
        fun risky(value: String) = AgentAction.parse("""{"action":"tap","element":1,"risky":$value}""").risky
        listOf("true", "\"true\"", "\"yes\"", "1", "\"high\"", "\"True\"").forEach { assertTrue(it, risky(it)) }
        listOf("false", "\"false\"", "\"no\"", "0", "null", "\"\"").forEach { assertFalse(it, risky(it)) }
        assertFalse(AgentAction.parse("""{"action":"tap"}""").risky)
    }

    @Test fun takesALineBreakAtTheEndForEnter() {
        val action = AgentAction.parse("{\"action\":\"type\",\"text\":\"one\\ntwo\\n\"}")
        assertEquals("one\ntwo", action.typedText())
        assertTrue(action.submits())
        assertFalse(AgentAction.parse("""{"action":"type","text":"one"}""").submits())
        listOf("true", "\"yes\"", "1", "\"True\"").forEach { assertTrue(it, AgentAction.parse("""{"action":"type","text":"a","append":$it}""").flag("append")) }
        listOf("false", "\"no\"", "0", "null", "\"\"").forEach { assertFalse(it, AgentAction.parse("""{"action":"type","text":"a","append":$it}""").flag("append")) }
    }

    @Test fun survivesNonsenseReplies() {
        val nested = "{\"action\":\"tap\",\"x\":" + "[".repeat(200_000) + "]".repeat(200_000) + "}"
        assertThrows(BadReplyException::class.java) { AgentAction.parse(nested) }
        val start = System.nanoTime()
        assertThrows(BadReplyException::class.java) { AgentAction.parse("{".repeat(200_000)) }
        assertTrue((System.nanoTime() - start) / 1e9 < 3)
    }

    @Test fun treatsNullThoughtAsNone() {
        assertEquals("", AgentAction.parse("""{"thought":null,"action":"home"}""").thought)
    }

    private fun address(url: String) = AgentAction.parse("""{"action":"open_url","url":"$url"}""").webAddress()

    @Test fun completesWebAddresses() {
        assertEquals("https://example.com/a?b=c", address("example.com/a?b=c"))
        assertEquals("https://example.com:8080/", address("example.com:8080/"))
        assertEquals("https://Example.com/A", address("HTTPS://Example.com/A"))
        assertEquals("http://example.com", address(" http://example.com "))
    }

    @Test fun refusesAddressesThatAreNotPlainWebPages() {
        assertNull(address(""))
        assertNull(address("tel:123"))
        assertNull(address("intent://x#Intent;end"))
        assertNull(address("javascript:alert(1)"))
        assertNull(address("https://bank.com@evil.test/"))
        assertNull(address("two words"))
        assertEquals("https://localhost:8080", address("localhost:8080"))
    }

    @Test fun acceptsCommonVariants() {
        val action = AgentAction.parse("""{"action":"CLICK","coordinate":[100, 250.5]}""")
        assertEquals("tap", action.name)
        assertEquals(100.0 to 250.5, action.point())
        assertEquals(3, AgentAction.parse("""{"action":"tap","element":"3"}""").element)
    }

    @Test(expected = BadReplyException::class) fun rejectsProse() {
        AgentAction.parse("I would tap the button.")
    }

    @Test(expected = BadReplyException::class) fun rejectsUnknownActions() {
        AgentAction.parse("""{"action":"format_phone"}""")
    }
}
