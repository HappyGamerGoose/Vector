package com.vector.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

class VlmClientTest {
    /** Lets a client ask a server on this computer that answers with [reply], and gives what came of it. */
    private fun ask(answerMs: Long = 60_000, reply: (Socket) -> Unit): String {
        ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { server ->
            thread(isDaemon = true) {
                try {
                    while (true) server.accept().use { socket ->
                        val input = socket.getInputStream().buffered()
                        var head = ""
                        while (!head.endsWith("\r\n\r\n")) head += input.read().toChar()
                        repeat(Regex("Content-Length: (\\d+)", RegexOption.IGNORE_CASE).find(head)!!.groupValues[1].toInt()) { input.read() }
                        reply(socket)
                    }
                } catch (_: IOException) { // The test is over.
                }
            }
            val endpoint = Endpoint.resolve("http://127.0.0.1:${server.localPort}/v1", null)!!
            return VlmClient(Config(endpoint, "", "m", CoordStyle.PIXELS, true), answerMs).complete("s", "p", null)
        }
    }

    private fun Socket.send(text: String) = getOutputStream().run { write(text.toByteArray()); flush() }

    private val answer = """{"choices":[{"message":{"content":"Hello"}}]}"""

    @Test
    fun `blank lines before the answer don't matter`() {
        assertEquals("Hello", ask { it.send("HTTP/1.1 200 OK\r\nConnection: close\r\n\r\n"); repeat(5) { _ -> it.send("\n"); Thread.sleep(50) }; it.send(answer) })
    }

    @Test
    fun `a server that never comes to an end is given up on`() {
        val start = System.nanoTime()
        val error = assertThrows(ApiException::class.java) {
            ask(answerMs = 1_000) { it.send("HTTP/1.1 200 OK\r\nConnection: close\r\n\r\n"); repeat(80) { _ -> it.send("\n"); Thread.sleep(100) } }
        }
        assertTrue(error.message, "didn’t finish its answer" in error.message!!)
        assertTrue(error.temporary)
        assertFalse(error.retryable)
        assertTrue((System.nanoTime() - start) / 1_000_000 < 5_000)
    }

    @Test
    fun `a redirect may not say where to`() {
        val error = assertThrows(ApiException::class.java) { ask { it.send("HTTP/1.1 302 Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n") } }
        assertFalse(error.message, "null" in error.message!!)
        val known = assertThrows(ApiException::class.java) { ask { it.send("HTTP/1.1 302 Found\r\nLocation: https://b.test/v1\r\nContent-Length: 0\r\nConnection: close\r\n\r\n") } }
        assertTrue(known.message, "https://b.test/v1" in known.message!!)
    }
}
