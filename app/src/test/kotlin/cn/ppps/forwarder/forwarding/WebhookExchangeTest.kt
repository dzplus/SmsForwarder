package cn.ppps.forwarder.forwarding

import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test

class WebhookExchangeTest {
    private class Loopback : AutoCloseable {
        private val listener = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        private val handlers = ConcurrentHashMap<String, (Socket) -> Unit>()
        val base = "http://127.0.0.1:${listener.localPort}"
        private val server = Thread {
            while (!listener.isClosed) {
                try {
                    listener.accept().use { peer ->
                        peer.soTimeout = 1_000
                        val input = peer.getInputStream().bufferedReader(StandardCharsets.US_ASCII)
                        val path = input.readLine()?.split(" ")?.getOrNull(1)
                        while (!input.readLine().isNullOrEmpty()) { }
                        if (path != null) handlers[path]?.invoke(peer)
                    }
                } catch (e: IOException) {
                    if (listener.isClosed) break
                }
            }
        }.apply { isDaemon = true; start() }

        fun on(path: String, handler: (Socket) -> Unit) { handlers[path] = handler }
        override fun close() { listener.close(); server.join(1_000) }
    }

    private fun localServer(block: (Loopback, String) -> Unit) = Loopback().use { block(it, it.base) }

    private fun Socket.respond(status: String, body: String = "", extra: String = "") {
        val bytes = body.toByteArray(StandardCharsets.US_ASCII)
        getOutputStream().use {
            it.write(("HTTP/1.1 $status\r\nConnection: close\r\n" +
                "Content-Length: ${bytes.size}\r\n$extra\r\n").toByteArray(StandardCharsets.US_ASCII))
            it.write(bytes)
            it.flush()
        }
    }

    private fun client(exchange: WebhookExchange, readMs: Long = 2_000) = OkHttpClient.Builder()
        .addNetworkInterceptor(exchange)
        .readTimeout(readMs, TimeUnit.MILLISECONDS)
        .build()

    @Test fun classifiesMatchingBodyAndNoContent() = localServer { server, base ->
        server.on("/ok") { it.respond("200 OK", "SYNTHETIC_OK") }
        server.on("/empty") { it.respond("204 No Content") }
        for ((path, match, expected) in listOf(
            Triple("/ok", "SYNTHETIC_OK", WebhookOutcome.ACCEPTED),
            Triple("/ok", "OTHER", WebhookOutcome.REJECTED),
            Triple("/empty", "", WebhookOutcome.ACCEPTED),
            Triple("/empty", "OTHER", WebhookOutcome.REJECTED)
        )) {
            val gate = WebhookExchange()
            client(gate).newCall(Request.Builder().url(base + path).build()).execute().use {
                assertEquals(expected, gate.outcome(match.isNotEmpty(), it.body()?.string(), match))
            }
        }
    }

    @Test fun blocksSecondExchangeEvenWhenOkHttpFollowsRedirects() = localServer { server, base ->
        val hits = AtomicInteger()
        server.on("/first") {
            hits.incrementAndGet()
            it.respond("307 Temporary Redirect", extra = "Location: /second\r\n")
        }
        server.on("/second") {
            hits.incrementAndGet()
            it.respond("204 No Content")
        }
        val gate = WebhookExchange()
        try {
            client(gate).newCall(Request.Builder().url("$base/first").build()).execute().close()
            fail("redirect must not produce a second application request")
        } catch (_: IOException) {
            assertEquals(1, hits.get())
            assertEquals(WebhookOutcome.REJECTED, gate.outcome(requiresMatch = false))
        }
    }

    @Test fun revokedClaimSendsNothingButReadTimeoutAfterRequestIsUnknown() = localServer { server, base ->
        val hits = AtomicInteger()
        server.on("/wait") {
            hits.incrementAndGet()
            Thread.sleep(350)
        }
        val request = Request.Builder().url("$base/wait").build()
        val blocked = WebhookExchange { false }
        try {
            client(blocked).newCall(request).execute().close()
            fail("revoked claim must not send")
        } catch (_: IOException) {
            assertEquals(WebhookOutcome.NOT_SENT, blocked.outcome(requiresMatch = false))
            assertEquals(0, hits.get())
        }
        val attempted = WebhookExchange()
        try {
            client(attempted, 150).newCall(request).execute().close()
            fail("must time out after sending")
        } catch (_: IOException) {
            assertEquals(WebhookOutcome.UNKNOWN, attempted.outcome(requiresMatch = false))
            assertFalse(attempted.outcome(requiresMatch = false).canAdvance)
            assertEquals(1, hits.get())
        }
    }
}
