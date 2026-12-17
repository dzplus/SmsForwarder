package cn.ppps.forwarder.workers

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import cn.ppps.forwarder.R
import cn.ppps.forwarder.database.entity.WebhookDispatch
import cn.ppps.forwarder.entity.MsgInfo
import cn.ppps.forwarder.entity.setting.WebhookSetting
import cn.ppps.forwarder.forwarding.WebhookOutcome
import cn.ppps.forwarder.forwarding.WebhookOutbox
import cn.ppps.forwarder.utils.SendUtils
import cn.ppps.forwarder.utils.sender.WebhookUtils
import com.google.gson.Gson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/** WorkManager inputs contain only opaque identifiers; live state is claimed in Room. */
class WebhookDeliveryWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val outbox = WebhookOutbox(applicationContext)
        val key = inputData.getString(DISPATCH_KEY)
        if (key == null) {
            // Compatibility with version 21 work already persisted by the foundation build.
            val adopted = outbox.adoptLegacy(
                inputData.getLong("webhookLogId", 0), inputData.getString("webhookRuleKey"),
                inputData.getBoolean("webhookManual", false), runAttemptCount > 0
            )
            if (adopted != null) enqueue(applicationContext, adopted)
            return@withContext Result.success()
        }
        val job = outbox.find(key) ?: return@withContext Result.success()
        suspend fun finish(from: Int, outcome: WebhookOutcome, advance: Boolean, reason: String? = null) {
            val next = outbox.finish(job, from, outcome, advance, reason)
            if (next != null) enqueue(applicationContext, next)
        }
        if (job.stage == WebhookDispatch.FINISHED) return@withContext Result.success()
        if (job.stage == WebhookDispatch.STARTED) {
            finish(WebhookDispatch.STARTED, WebhookOutcome.UNKNOWN, false)
            return@withContext Result.success()
        }
        val record = outbox.record(job.logId) ?: return@withContext Result.success()
        val stored = record.msg
        val rule = record.rule
        val sender = rule.senderList.getOrNull(job.senderIndex)
        if (stored.type != "sms" || rule.status != 1 || sender == null ||
            sender.id != record.logs.senderId || sender.type != record.sender.type ||
            sender.jsonSetting != record.sender.jsonSetting || WebhookOutbox.fingerprint(rule) != job.ruleKey) {
            finish(WebhookDispatch.QUEUED, WebhookOutcome.NOT_SENT, false, "Rule or channel changed; request not sent")
            return@withContext Result.success()
        }
        if (SendUtils.isGlobalQuiet() || SendUtils.isRuleQuiet(rule)) {
            finish(WebhookDispatch.QUEUED, WebhookOutcome.NOT_SENT, false,
                applicationContext.getString(R.string.silent_time_period))
            return@withContext Result.success()
        }
        val message = MsgInfo(stored.type, stored.from, stored.content, stored.time,
            stored.simInfo, stored.simSlot, stored.subId, stored.callType)
        if (sender.status != 1) {
            finish(WebhookDispatch.QUEUED, WebhookOutcome.NOT_SENT, true,
                applicationContext.getString(R.string.sender_disabled))
            return@withContext Result.success()
        }
        if (!job.webhook) {
            if (!outbox.begin(key)) return@withContext Result.success()
            SendUtils.sendMsgSender(message, rule, job.senderIndex, job.logId, stored.id)
            outbox.handedOff(key)
            return@withContext Result.success()
        }
        val setting = try {
            Gson().fromJson(sender.jsonSetting, WebhookSetting::class.java)
        } catch (_: RuntimeException) {
            null
        }
        if (setting == null) {
            finish(WebhookDispatch.QUEUED, WebhookOutcome.NOT_SENT, true)
            return@withContext Result.success()
        }
        val claimed = AtomicBoolean()
        val quietAtSend = AtomicBoolean()
        val outcome = try {
            suspendCancellableCoroutine { continuation ->
                val call = WebhookUtils.sendAttempt(setting, message, rule, claim = {
                    // Connection establishment can take time. Check quiet hours and live config
                    // again at the last boundary before an application request can be written.
                    val quiet = SendUtils.isGlobalQuiet() || SendUtils.isRuleQuiet(rule)
                    quietAtSend.set(quiet)
                    continuation.isActive && !quiet && outbox.beginWebhook(job).also { claimed.set(it) }
                }) { continuation.resume(it) }
                continuation.invokeOnCancellation { call.dispose() }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (claimed.get()) WebhookOutcome.UNKNOWN else WebhookOutcome.NOT_SENT
        }
        finish(if (claimed.get()) WebhookDispatch.STARTED else WebhookDispatch.QUEUED, outcome,
            !quietAtSend.get(), if (quietAtSend.get()) applicationContext.getString(R.string.silent_time_period) else null)
        Result.success()
    }

    companion object {
        private const val DISPATCH_KEY = "dispatchKey"

        internal fun enqueue(context: Context, key: String) {
            val work = OneTimeWorkRequestBuilder<WebhookDeliveryWorker>()
                .setInputData(workDataOf(DISPATCH_KEY to key)).build()
            WorkManager.getInstance(context).enqueueUniqueWork("webhook-dispatch:$key", ExistingWorkPolicy.KEEP, work)
        }
    }
}

/** Repairs the gap between committing to Room and WorkManager accepting a wake-up. */
class WebhookRecoveryWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val outbox = WebhookOutbox(applicationContext)
        outbox.unfinishedKeys().forEach { WebhookDeliveryWorker.enqueue(applicationContext, it) }
        Result.success()
    }

    companion object {
        internal fun schedule(context: Context) {
            val manager = WorkManager.getInstance(context)
            manager.enqueueUniqueWork("webhook-outbox-startup", ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<WebhookRecoveryWorker>().build())
            manager.enqueueUniquePeriodicWork("webhook-outbox-periodic", ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<WebhookRecoveryWorker>(15, TimeUnit.MINUTES).build())
        }
    }
}
