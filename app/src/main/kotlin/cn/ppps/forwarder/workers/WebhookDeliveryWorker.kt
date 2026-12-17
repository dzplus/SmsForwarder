package cn.ppps.forwarder.workers

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import cn.ppps.forwarder.R
import cn.ppps.forwarder.core.Core
import cn.ppps.forwarder.database.entity.Rule
import cn.ppps.forwarder.entity.MsgInfo
import cn.ppps.forwarder.entity.setting.WebhookSetting
import cn.ppps.forwarder.forwarding.WebhookOutcome
import cn.ppps.forwarder.utils.SENDER_LOGIC_RETRY
import cn.ppps.forwarder.utils.SendUtils
import cn.ppps.forwarder.utils.TYPE_WEBHOOK
import cn.ppps.forwarder.utils.sender.WebhookUtils
import com.google.gson.Gson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume

/** A persisted history row is the source of truth; WorkManager carries no message or credentials. */
class WebhookDeliveryWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val logId = inputData.getLong(LOG_ID, 0)
        val record = Core.logs.findOne(logId) ?: return@withContext Result.success()
        if (runAttemptCount > 0) {
            // A previous process may have sent the request. Never repeat an ambiguous attempt.
            finish(logId, WebhookOutcome.UNKNOWN)
            return@withContext Result.success()
        }
        if (Core.logs.markWebhookPending(logId) != 1) return@withContext Result.success()
        val stored = record.msg
        val rule = record.rule
        if (inputData.getBoolean(MANUAL, false)) rule.senderLogic = SENDER_LOGIC_RETRY
        val senderIndex = rule.senderList.indexOfFirst { it.id == record.logs.senderId }
        val sender = rule.senderList.getOrNull(senderIndex)
        if (stored.type != "sms" || rule.status != 1 || record.sender.status != 1 ||
            sender == null || sender.type != TYPE_WEBHOOK || sender.status != 1 ||
            record.sender.type != TYPE_WEBHOOK || record.sender.jsonSetting != sender.jsonSetting ||
            inputData.getString(RULE_KEY) != fingerprint(rule)
        ) {
            finish(logId, WebhookOutcome.REJECTED, "Rule or channel changed; request not sent")
            return@withContext Result.success()
        }
        val message = MsgInfo(stored.type, stored.from, stored.content, stored.time,
            stored.simInfo, stored.simSlot, stored.subId, stored.callType)
        val outcome = try {
            val setting = Gson().fromJson(sender.jsonSetting, WebhookSetting::class.java)
                ?: throw IllegalArgumentException("Invalid Webhook setting")
            suspendCancellableCoroutine { continuation ->
                val call = WebhookUtils.sendAttempt(setting, message, rule) { continuation.resume(it) }
                continuation.invokeOnCancellation { call.dispose() }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IllegalArgumentException) {
            WebhookOutcome.REJECTED
        } catch (_: Exception) {
            WebhookOutcome.UNKNOWN
        }
        // One terminal state wins; only its writer can schedule a continuation.
        if (finish(logId, outcome) && outcome.canAdvance) {
            SendUtils.senderLogic(outcome.logStatus, message, rule, senderIndex, stored.id)
        }
        Result.success()
    }

    private fun finish(logId: Long, result: WebhookOutcome, reason: String = WebhookUtils.summary(result)): Boolean {
        val detail = reason.ifBlank { applicationContext.getString(R.string.request_succeeded) }
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
        return Core.logs.finishWebhook(logId, result.logStatus, "$detail\nAt $time") == 1
    }

    companion object {
        private const val LOG_ID = "webhookLogId"
        private const val RULE_KEY = "webhookRuleKey"
        private const val MANUAL = "webhookManual"

        internal fun enqueue(context: Context, logId: Long, rule: Rule) {
            val work = OneTimeWorkRequestBuilder<WebhookDeliveryWorker>().setInputData(workDataOf(
                LOG_ID to logId, RULE_KEY to fingerprint(rule), MANUAL to (rule.senderLogic == SENDER_LOGIC_RETRY)
            )).build()
            WorkManager.getInstance(context).enqueueUniqueWork("webhook-history-$logId", ExistingWorkPolicy.KEEP, work)
        }

        private fun fingerprint(rule: Rule): String = MessageDigest.getInstance("SHA-256")
            .digest(Gson().toJson(listOf(
                rule.id, rule.type, rule.filed, rule.check, rule.value, rule.senderId,
                rule.smsTemplate, rule.regexReplace, rule.simSlot, rule.status, rule.senderLogic,
                rule.silentPeriodStart, rule.silentPeriodEnd, rule.silentDayOfWeek, rule.title,
                rule.senderList.map { listOf(it.id, it.type, it.status, it.jsonSetting) }
            )).toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
}
