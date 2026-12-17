package cn.ppps.forwarder.forwarding

import android.content.Context
import androidx.room.withTransaction
import cn.ppps.forwarder.R
import cn.ppps.forwarder.database.AppDatabase
import cn.ppps.forwarder.database.entity.Logs
import cn.ppps.forwarder.database.entity.Msg
import cn.ppps.forwarder.database.entity.Rule
import cn.ppps.forwarder.database.entity.WebhookDispatch
import cn.ppps.forwarder.utils.SENDER_LOGIC_RETRY
import cn.ppps.forwarder.utils.TYPE_WEBHOOK
import cn.ppps.forwarder.utils.sender.WebhookUtils
import com.google.gson.Gson
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/** Room is authoritative. WorkManager is a recoverable wake-up, not the deduplication record. */
internal class WebhookOutbox(private val context: Context) {
    private val db = AppDatabase.getInstance(context)
    private val queue = db.webhookDispatchDao()
    private val logs = db.logsDao()

    suspend fun registerIncoming(source: String, msg: Msg, webhookRules: List<Rule>): Pair<Long, List<String>> =
        db.withTransaction {
            val existingMsgId = webhookRules.firstNotNullOfOrNull { rule ->
                queue.find("incoming:$source:${rule.id}")?.let { logs.findOne(it.logId)?.msg?.id }
            }
            val msgId = existingMsgId ?: db.msgDao().insert(msg)
            val keys = webhookRules.map { rule -> create("incoming:$source:${rule.id}", msgId, rule, 0) }
            msgId to keys
        }

    suspend fun registerHop(msgId: Long, rule: Rule, senderIndex: Int): String =
        db.withTransaction { create(hopKey(msgId, rule.id, senderIndex), msgId, rule, senderIndex) }

    private suspend fun create(key: String, msgId: Long, rule: Rule, senderIndex: Int): String {
        if (queue.find(key) == null) {
            val sender = rule.senderList[senderIndex]
            val logId = logs.insert(Logs(0, rule.type, msgId, rule.id, sender.id))
            check(logId > 0L)
            queue.insert(WebhookDispatch(key, logId, senderIndex, fingerprint(rule), false, sender.type == TYPE_WEBHOOK))
        }
        return key
    }

    enum class ManualResult { QUEUED, ALREADY_QUEUED, NOT_AVAILABLE }

    fun registerManual(logId: Long): Pair<ManualResult, String?> = db.runInTransaction<Pair<ManualResult, String?>> {
        val record = logs.findOne(logId) ?: return@runInTransaction ManualResult.NOT_AVAILABLE to null
        if (record.msg.type != "sms" || record.sender.type != TYPE_WEBHOOK) {
            return@runInTransaction ManualResult.NOT_AVAILABLE to null
        }
        if (queue.activeForLog(logId) != 0) return@runInTransaction ManualResult.ALREADY_QUEUED to null
        val step = record.rule.senderList.indexOfFirst { it.id == record.logs.senderId }
        if (step < 0) return@runInTransaction ManualResult.NOT_AVAILABLE to null
        val key = "manual:$logId:${UUID.randomUUID()}"
        queue.insert(WebhookDispatch(key, logId, step, fingerprint(record.rule), true, true))
        check(logs.markWebhookPending(logId) == 1)
        ManualResult.QUEUED to key
    }

    /** Recover unfinished work created by the previous beta without creating a second live attempt. */
    fun adoptLegacy(logId: Long, legacyFingerprint: String?, manual: Boolean, previouslyRan: Boolean): String? =
        db.runInTransaction<String?> {
            val record = logs.findOne(logId) ?: return@runInTransaction null
            val key = "legacy:$logId"
            if (queue.find(key) != null) return@runInTransaction key
            if (queue.managedForLog(logId) != 0 || record.sender.type != TYPE_WEBHOOK) return@runInTransaction null
            val step = record.rule.senderList.indexOfFirst { it.id == record.logs.senderId }
            val expected = fingerprint(if (manual) record.rule.copy(senderLogic = SENDER_LOGIC_RETRY) else record.rule)
            if (previouslyRan || step < 0 || expected != legacyFingerprint) {
                val outcome = if (previouslyRan) WebhookOutcome.UNKNOWN else WebhookOutcome.NOT_SENT
                logs.finishWebhook(logId, outcome.logStatus, detail(outcome))
                null
            } else {
                queue.insert(WebhookDispatch(key, logId, step, fingerprint(record.rule), manual, true))
                check(logs.markWebhookPending(logId) == 1)
                key
            }
        }

    fun find(key: String) = queue.find(key)
    fun record(logId: Long) = logs.findOne(logId)
    fun unfinishedKeys() = queue.unfinishedKeys()
    fun hasActive(logId: Long) = queue.activeForLog(logId) != 0

    /** Mark the dispatch boundary, not the WorkManager invocation, as possibly sent. */
    fun begin(key: String): Boolean = queue.transition(key, WebhookDispatch.QUEUED, WebhookDispatch.STARTED) == 1

    fun beginWebhook(job: WebhookDispatch): Boolean = db.runInTransaction<Boolean> {
        val record = logs.findOne(job.logId) ?: return@runInTransaction false
        fingerprint(record.rule) == job.ruleKey && record.sender.status == 1 && begin(job.key)
    }

    suspend fun finish(job: WebhookDispatch, from: Int, outcome: WebhookOutcome,
                       allowContinuation: Boolean, reason: String? = null): String? = db.withTransaction {
        if (queue.transition(job.key, from, WebhookDispatch.FINISHED) != 1) return@withTransaction null
        if (logs.finishWebhook(job.logId, outcome.logStatus, detail(outcome, reason)) != 1) return@withTransaction null
        if (!allowContinuation || !outcome.canAdvance || job.manual) return@withTransaction null
        val record = logs.findOne(job.logId) ?: return@withTransaction null
        val rule = record.rule
        // Never dispatch a different next destination after a rule/channel edit.
        if (fingerprint(rule) != job.ruleKey ||
            !ForwardingPolicy.advance(rule.senderLogic, outcome.logStatus, job.senderIndex < rule.senderList.lastIndex)) {
            return@withTransaction null
        }
        val index = job.senderIndex + 1
        create(hopKey(record.msg.id, rule.id, index), record.msg.id, rule, index)
    }

    /** Legacy transports own their existing callback and log semantics after handoff. */
    fun handedOff(key: String) = queue.transition(key, WebhookDispatch.STARTED, WebhookDispatch.FINISHED)

    private fun detail(outcome: WebhookOutcome, reason: String? = null): String {
        val summary = reason ?: WebhookUtils.summary(outcome).ifBlank { context.getString(R.string.request_succeeded) }
        val now = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
        return "$summary\nAt $now"
    }

    companion object {
        private fun hopKey(msgId: Long, ruleId: Long, index: Int) = "hop:$msgId:$ruleId:$index"

        fun fingerprint(rule: Rule): String = MessageDigest.getInstance("SHA-256")
            .digest(Gson().toJson(listOf(
                rule.id, rule.type, rule.filed, rule.check, rule.value, rule.senderId,
                rule.smsTemplate, rule.regexReplace, rule.simSlot, rule.status, rule.senderLogic,
                rule.silentPeriodStart, rule.silentPeriodEnd, rule.silentDayOfWeek, rule.title,
                rule.senderList.map { listOf(it.id, it.type, it.status, it.jsonSetting) }
            )).toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
}
