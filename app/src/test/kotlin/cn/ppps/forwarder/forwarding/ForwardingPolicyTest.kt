package cn.ppps.forwarder.forwarding

import org.junit.Assert.*
import org.junit.Test

class ForwardingPolicyTest {
    @Test fun preservesExpressionGroupingAndWhitespace() {
        assertTrue(ForwardingPolicy.matchesText("ab", "contain", " a && b || z "))
        assertFalse(ForwardingPolicy.matchesText("a", "contain", "a && b || z"))
        assertTrue(ForwardingPolicy.matchesText(" a ", "is", " a "))
        assertFalse(ForwardingPolicy.matchesText("a", "is", " a "))
        assertTrue(ForwardingPolicy.matchesText("Example", "regex", "^exa"))
        assertFalse(ForwardingPolicy.matchesText("Example", "regex", "["))
    }

    @Test fun supportsQuietDaysAndPeriodsIndependently() {
        assertFalse(ForwardingPolicy.isQuiet(emptySet(), 2, false, false))
        assertTrue(ForwardingPolicy.isQuiet(setOf(2), 2, false, false))
        assertFalse(ForwardingPolicy.isQuiet(setOf(2), 2, true, false))
        assertFalse(ForwardingPolicy.isQuiet(setOf(2), 3, true, true))
        assertTrue(ForwardingPolicy.isQuiet(emptySet(), 3, true, true))
    }

    @Test fun legacyModesAndManualRetryDoNotChange() {
        assertTrue(ForwardingPolicy.advance("ALL", 0, true))
        assertTrue(ForwardingPolicy.advance("UntilFail", 2, true))
        assertFalse(ForwardingPolicy.advance("UntilFail", 0, true))
        assertTrue(ForwardingPolicy.advance("UntilSuccess", 0, true))
        assertFalse(ForwardingPolicy.advance("UntilSuccess", 2, true))
        assertFalse(ForwardingPolicy.advance("Retry", 2, true))
        assertFalse(ForwardingPolicy.advance("ALL", 2, false))
    }

    @Test fun classifiesHttpAndUnknownWithoutASecondWriter() {
        assertEquals(WebhookOutcome.ACCEPTED, WebhookOutcome.fromHttp(200, true, true))
        assertEquals(WebhookOutcome.ACCEPTED, WebhookOutcome.fromHttp(204, false, false))
        assertEquals(WebhookOutcome.REJECTED, WebhookOutcome.fromHttp(204, true, false))
        assertEquals(WebhookOutcome.REJECTED, WebhookOutcome.fromHttp(200, true, false))
        assertEquals(WebhookOutcome.REJECTED, WebhookOutcome.fromHttp(500, true, true))
        assertFalse(WebhookOutcome.fromHttp(null, false, false).canAdvance)
    }
}
