package cn.ppps.forwarder.utils

import android.annotation.SuppressLint
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import cn.ppps.forwarder.R
import cn.ppps.forwarder.core.Core
import cn.ppps.forwarder.forwarding.ForwardingPolicy
import cn.ppps.forwarder.forwarding.WebhookOutbox
import cn.ppps.forwarder.database.entity.MsgAndLogs
import cn.ppps.forwarder.database.entity.Rule
import cn.ppps.forwarder.entity.MsgInfo
import cn.ppps.forwarder.entity.result.SendResponse
import cn.ppps.forwarder.entity.setting.EmailSetting
import cn.ppps.forwarder.entity.setting.SmsSetting
import cn.ppps.forwarder.entity.setting.SocketSetting
import cn.ppps.forwarder.entity.setting.WebhookSetting
import cn.ppps.forwarder.entity.setting.WeworkAgentSetting
import cn.ppps.forwarder.entity.setting.WeworkRobotSetting
import cn.ppps.forwarder.utils.sender.EmailUtils
import cn.ppps.forwarder.utils.sender.SmsUtils
import cn.ppps.forwarder.utils.sender.SocketUtils
import cn.ppps.forwarder.utils.sender.WebhookUtils
import cn.ppps.forwarder.utils.sender.WeworkAgentUtils
import cn.ppps.forwarder.utils.sender.WeworkRobotUtils
import cn.ppps.forwarder.workers.SendLogicWorker
import cn.ppps.forwarder.workers.SendWorker
import cn.ppps.forwarder.workers.UpdateLogsWorker
import cn.ppps.forwarder.workers.WebhookDeliveryWorker
import com.google.gson.Gson
import com.jeremyliao.liveeventbus.LiveEventBus
import com.xuexiang.xutil.XUtil
import com.xuexiang.xutil.resource.ResUtils.getString
import java.util.Calendar

object SendUtils {
    private const val TAG = "SendUtils"

    //重新匹配规则并发送消息
    fun rematchSendMsg(item: MsgAndLogs) {
        if (item.msg.type != "sms") return
        val msgInfo = MsgInfo(item.msg.type, item.msg.from, item.msg.content, item.msg.time, item.msg.simInfo, item.msg.simSlot, item.msg.subId)

        val request = OneTimeWorkRequestBuilder<SendWorker>().setInputData(
            workDataOf(
                Worker.SEND_MSG_INFO to Gson().toJson(msgInfo)
            )
        ).build()
        WorkManager.getInstance(XUtil.getContext()).enqueue(request)
    }

    internal fun isGlobalQuiet(): Boolean =
        SettingUtils.silentPeriodStart != SettingUtils.silentPeriodEnd &&
            DataProvider.isCurrentTimeInPeriod(SettingUtils.silentPeriodStart, SettingUtils.silentPeriodEnd)

    internal fun isRuleQuiet(rule: Rule): Boolean {
        val days = rule.silentDayOfWeek.split(",").mapNotNull { it.trim().toIntOrNull() }.toSet()
        val hasPeriod = rule.silentPeriodStart != rule.silentPeriodEnd
        return ForwardingPolicy.isQuiet(
            days, Calendar.getInstance().get(Calendar.DAY_OF_WEEK), hasPeriod,
            hasPeriod && DataProvider.isCurrentTimeInPeriod(rule.silentPeriodStart, rule.silentPeriodEnd)
        )
    }

    //重试发送消息
    internal fun retrySendMsg(logId: Long): WebhookOutbox.ManualResult {
        val item = Core.logs.findOne(logId) ?: return WebhookOutbox.ManualResult.NOT_AVAILABLE
        if (item.msg.type != "sms") return WebhookOutbox.ManualResult.NOT_AVAILABLE
        val context = XUtil.getContext()
        val outbox = WebhookOutbox(context)
        if (item.sender.type == TYPE_WEBHOOK) {
            val (result, key) = outbox.registerManual(logId)
            if (key != null) WebhookDeliveryWorker.enqueue(context, key)
            return result
        }
        if (outbox.hasActive(logId)) return WebhookOutbox.ManualResult.ALREADY_QUEUED
        val msgInfo = MsgInfo(item.msg.type, item.msg.from, item.msg.content, item.msg.time, item.msg.simInfo, item.msg.simSlot, item.msg.subId)

        var senderIndex = -1
        for (sender in item.rule.senderList) {
            if (item.logs.senderId == sender.id) {
                senderIndex = item.rule.senderList.indexOf(sender)
                break
            }
        }

        if (senderIndex < 0) return WebhookOutbox.ManualResult.NOT_AVAILABLE
        val rule = item.rule.copy(senderLogic = SENDER_LOGIC_RETRY)
        sendMsgSender(msgInfo, rule, senderIndex, logId, item.msg.id)
        return WebhookOutbox.ManualResult.QUEUED
    }

    //匹配发送通道发送消息
    @SuppressLint("SimpleDateFormat")
    fun sendMsgSender(msgInfo: MsgInfo, rule: Rule, senderIndex: Int = 0, logId: Long = 0L, msgId: Long = 0L) {
        if (msgInfo.type != "sms") return
        try {
            val sender = rule.senderList[senderIndex]
            if (sender.status != 1) {
                updateLogs(logId, 0, getString(R.string.sender_disabled))
                senderLogic(0, msgInfo, rule, senderIndex, msgId)
                return
            }

            //免打扰(禁用转发)：日期段 与 时间段 为「与」关系，且至少配置一项才生效
            //未配置星期视为「不限星期」，未配置时段视为「不限时段」，二者都命中才拦截
            if (isRuleQuiet(rule)) {
                Log.d(TAG, "免打扰(禁用转发)时间段")
                updateLogs(logId, 0, getString(R.string.silent_time_period))
                senderLogic(0, msgInfo, rule, senderIndex, msgId)
                return
            }

            when (sender.type) {
                TYPE_EMAIL -> {
                    val settingVo = Gson().fromJson(sender.jsonSetting, EmailSetting::class.java)
                    EmailUtils.sendMsg(settingVo, msgInfo, rule, senderIndex, logId, msgId)
                }

                TYPE_WEBHOOK -> {
                    // Only synthetic/channel tests lack a saved history row.
                    check(logId <= 0L && msgId <= 0L) { "Persisted Webhook must use the outbox" }
                    val setting = Gson().fromJson(sender.jsonSetting, WebhookSetting::class.java)
                    WebhookUtils.sendAttempt(setting, msgInfo, rule) { outcome ->
                        updateLogs(logId, outcome.logStatus, WebhookUtils.summary(outcome))
                        if (outcome.canAdvance) senderLogic(outcome.logStatus, msgInfo, rule, senderIndex, msgId)
                    }
                }

                TYPE_WEWORK_ROBOT -> {
                    val settingVo = Gson().fromJson(sender.jsonSetting, WeworkRobotSetting::class.java)
                    WeworkRobotUtils.sendMsg(settingVo, msgInfo, rule, senderIndex, logId, msgId)
                }

                TYPE_WEWORK_AGENT -> {
                    val settingVo = Gson().fromJson(sender.jsonSetting, WeworkAgentSetting::class.java)
                    WeworkAgentUtils.sendMsg(settingVo, msgInfo, rule, senderIndex, logId, msgId)
                }

                TYPE_SMS -> {
                    val settingVo = Gson().fromJson(sender.jsonSetting, SmsSetting::class.java)
                    SmsUtils.sendMsg(settingVo, msgInfo, rule, senderIndex, logId, msgId)
                }

                TYPE_SOCKET -> {
                    val settingVo = Gson().fromJson(sender.jsonSetting, SocketSetting::class.java)
                    SocketUtils.sendMsg(settingVo, msgInfo, rule, senderIndex, logId, msgId)
                }

                else -> {
                    updateLogs(logId, 0, getString(R.string.unknown_sender))
                    senderLogic(0, msgInfo, rule, senderIndex, msgId)
                }
            }
        } catch (e: Exception) {
            updateLogs(logId, 0, e.javaClass.simpleName)
            senderLogic(0, msgInfo, rule, senderIndex, msgId)
        }
    }

    //发送通道执行逻辑：ALL=全部执行, UntilFail=失败即终止, UntilSuccess=成功即终止, Retry=重试发送
    fun senderLogic(status: Int, msgInfo: MsgInfo, rule: Rule?, senderIndex: Int = 0, msgId: Long = 0L) {
        if (rule == null) return

        if (ForwardingPolicy.advance(rule.senderLogic, status, senderIndex < rule.senderList.lastIndex)) {
            val request = OneTimeWorkRequestBuilder<SendLogicWorker>().setInputData(
                workDataOf(
                    Worker.SEND_MSG_INFO to Gson().toJson(msgInfo),
                    //Worker.ruleId to rule.id,
                    Worker.RULE to Gson().toJson(rule),
                    Worker.SENDER_INDEX to senderIndex + 1,
                    Worker.MSG_ID to msgId,
                )
            ).build()
            WorkManager.getInstance(XUtil.getContext()).enqueue(request)
        }
    }

    //更新转发日志状态
    fun updateLogs(logId: Long?, status: Int, response: String) {

        //自动任务的不需要吐司或者更新日志
        if (logId == -1L || status < 0) return

        //测试的没有记录ID，这里取巧了
        if (logId == null || logId == 0L) {
            if (status == 2) {
                LiveEventBus.get(EVENT_TOAST_SUCCESS, String::class.java).post(getString(R.string.request_succeeded))
            } else if (status == 0) {
                LiveEventBus.get(EVENT_TOAST_ERROR, String::class.java).post(if (response.isBlank()) getString(R.string.request_failed).trimEnd('：', ':', ' ') else String.format(getString(R.string.request_failed_tips), response))
            }
            return
        }

        val detail = if (response.isNotBlank()) response else
            getString(if (status == 2) R.string.request_succeeded else R.string.request_failed).trimEnd('：', ':', ' ')
        val sendResponse = SendResponse(logId, status, detail)
        val request = OneTimeWorkRequestBuilder<UpdateLogsWorker>().setInputData(
            workDataOf(
                Worker.UPDATE_LOGS to Gson().toJson(sendResponse),
                Worker.UPDATE_LOGS_SUMMARY_ONLY to true
            )
        ).build()
        WorkManager.getInstance(XUtil.getContext()).enqueue(request)
    }

}