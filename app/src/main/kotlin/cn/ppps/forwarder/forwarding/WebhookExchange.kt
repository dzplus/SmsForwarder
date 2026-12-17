package cn.ppps.forwarder.forwarding

import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.Interceptor
import okhttp3.Response

/** A request may establish routes, but only one application exchange may carry its payload. */
internal class WebhookExchange(private val claim: () -> Boolean = { true }) : Interceptor {
    private val first = AtomicBoolean()
    private val started = AtomicBoolean()
    private val status = AtomicInteger(-1)

    override fun intercept(chain: Interceptor.Chain): Response {
        if (!first.compareAndSet(false, true) || !claim()) {
            throw IOException("Additional Webhook exchange not permitted")
        }
        started.set(true)
        return chain.proceed(chain.request()).also { status.set(it.code()) }
    }

    fun outcome(requiresMatch: Boolean, body: String? = null, match: String = ""): WebhookOutcome {
        val code = status.get().takeIf { it > 0 }
        return when {
            code == null -> if (started.get()) WebhookOutcome.UNKNOWN else WebhookOutcome.NOT_SENT
            !requiresMatch || body != null || code !in 200..299 || code == 204 || code == 205 ->
                WebhookOutcome.fromHttp(code, requiresMatch, body?.contains(match) == true)
            else -> WebhookOutcome.UNKNOWN
        }
    }
}
