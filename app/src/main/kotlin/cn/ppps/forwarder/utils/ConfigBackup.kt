package cn.ppps.forwarder.utils

import cn.ppps.forwarder.App
import cn.ppps.forwarder.core.Core
import cn.ppps.forwarder.database.entity.Rule
import cn.ppps.forwarder.database.entity.Sender
import cn.ppps.forwarder.entity.CloneInfo

/** JSON-only, local backups. Never deserialize legacy Java preference blobs. */
object ConfigBackup {
    fun exportSettings(): CloneInfo {
        val senders = Core.sender.getAllNonCache().filter { isSmsChannel(it.type) }
        return CloneInfo(
            versionCode = AppUtils.getAppVersionCode(),
            versionName = AppUtils.getAppVersionName(),
            senderList = senders,
            ruleList = supportedRules(Core.rule.getAllNonCache(), senders),
        )
    }

    internal fun supportedRules(rules: List<Rule>, senders: List<Sender>): List<Rule> {
        val kept = senders.filter { isSmsChannel(it.type) }.associateBy { it.id }
        return rules.filter { it.type == "sms" }.mapNotNull { rule ->
            val ids = rule.senderList.orEmpty().map { it.id }.ifEmpty { listOf(rule.senderId) }
            val supported = ids.distinct().mapNotNull(kept::get)
            if (supported.isEmpty()) null else rule.copy(senderId = supported.first().id, senderList = supported)
        }
    }

    fun restoreSettings(backup: CloneInfo) {
        require(backup.versionCode > 0) { "Missing backup version" }
        require(backup.senderList != null && backup.ruleList != null) { "Missing channel or rule list" }
        val senders = backup.senderList.orEmpty().filter { isSmsChannel(it.type) }
        val ids = senders.map { it.id }.toSet()
        val rules = supportedRules(backup.ruleList.orEmpty(), senders)
        require(ids.size == senders.size && ids.all { it > 0 }) { "Invalid channel IDs" }
        require(senders.isNotEmpty() || backup.senderList.orEmpty().isEmpty()) { "No supported channels in backup" }
        (Core.app as App).database.runInTransaction(Runnable {
            Core.logs.deleteAll()
            Core.msg.deleteAll()
            Core.rule.deleteAll()
            Core.sender.deleteAll()
            senders.forEach { Core.sender.insert(it) }
            rules.forEach { Core.rule.insert(it) }
        })
    }
}
