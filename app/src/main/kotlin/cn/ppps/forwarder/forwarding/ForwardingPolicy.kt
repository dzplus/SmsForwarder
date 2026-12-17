package cn.ppps.forwarder.forwarding

import cn.ppps.forwarder.utils.CHECK_CONTAIN
import cn.ppps.forwarder.utils.CHECK_END_WITH
import cn.ppps.forwarder.utils.CHECK_IS
import cn.ppps.forwarder.utils.CHECK_NOT_CONTAIN
import cn.ppps.forwarder.utils.CHECK_NOT_IS
import cn.ppps.forwarder.utils.CHECK_REGEX
import cn.ppps.forwarder.utils.CHECK_START_WITH
import cn.ppps.forwarder.utils.SENDER_LOGIC_ALL
import cn.ppps.forwarder.utils.SENDER_LOGIC_UNTIL_FAIL
import cn.ppps.forwarder.utils.SENDER_LOGIC_UNTIL_SUCCESS
import java.util.regex.Pattern
import java.util.regex.PatternSyntaxException

/** Decisions only. Android time, database and transport live at the edges. */
internal object ForwardingPolicy {
    fun matchesText(actual: String, operator: String, expression: String): Boolean {
        fun matches(expected: String): Boolean = when (operator) {
            CHECK_IS -> actual == expected
            CHECK_NOT_IS -> actual != expected
            CHECK_CONTAIN -> actual.contains(expected)
            CHECK_NOT_CONTAIN -> !actual.contains(expected)
            CHECK_START_WITH -> actual.startsWith(expected)
            CHECK_END_WITH -> actual.endsWith(expected)
            CHECK_REGEX -> try {
                Pattern.compile(expected, Pattern.CASE_INSENSITIVE).matcher(actual).find()
            } catch (_: PatternSyntaxException) { false }
            else -> false
        }
        return if ("&&" in expression || "||" in expression) {
            expression.split("||").any { group -> group.split("&&").all { matches(it.trim()) } }
        } else matches(expression)
    }

    fun isQuiet(days: Set<Int>, dayOfWeek: Int, hasPeriod: Boolean, inPeriod: Boolean): Boolean =
        (days.isNotEmpty() || hasPeriod) &&
            (days.isEmpty() || dayOfWeek in days) && (!hasPeriod || inPeriod)

    fun advance(mode: String, status: Int, hasNext: Boolean): Boolean =
        hasNext && when (mode) {
            SENDER_LOGIC_ALL -> true
            SENDER_LOGIC_UNTIL_FAIL -> status == 2
            SENDER_LOGIC_UNTIL_SUCCESS -> status == 0
            else -> false
        }
}

internal enum class WebhookOutcome(val logStatus: Int, val canAdvance: Boolean) {
    ACCEPTED(2, true),
    REJECTED(0, true),
    NOT_SENT(0, true),
    UNKNOWN(0, false);

    companion object {
        fun fromHttp(status: Int?, requiresMatch: Boolean, matchFound: Boolean): WebhookOutcome =
            when {
                status == null -> UNKNOWN
                status !in 200..299 -> REJECTED
                requiresMatch && !matchFound -> REJECTED
                else -> ACCEPTED
            }
    }
}
