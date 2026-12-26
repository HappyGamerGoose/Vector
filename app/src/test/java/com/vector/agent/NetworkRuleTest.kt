package com.vector.agent

import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkRuleTest {
    /** 16843009 has no dots, so it looks like a local name, but it is another way to write 1.1.1.1. */
    @Test fun refusesUnencryptedRequestsThatLeaveTheLocalNetwork() {
        listOf("1.1.1.1", "16843009").forEach { host ->
            val endpoint = Endpoint("http://$host/v1/chat/completions", host, ApiFormat.OPENAI, exposed = false)
            val config = Config(endpoint, "key", "model", CoordStyle.PIXELS, maxSteps = 1, confirmRisky = true)
            val error = assertThrows(ApiException::class.java) { VlmClient(config).complete("", "", null) }
            assertTrue(error.message, error.message!!.contains("needs an https address"))
        }
    }
}
