package cn.ppps.forwarder.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** Scheduling metadata only. The history row owns the message and channel references. */
@Entity(
    foreignKeys = [ForeignKey(entity = Logs::class, parentColumns = ["id"],
        childColumns = ["log_id"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("log_id"), Index("stage")]
)
data class WebhookDispatch(
    @PrimaryKey val key: String,
    @ColumnInfo(name = "log_id") val logId: Long,
    @ColumnInfo(name = "sender_index") val senderIndex: Int,
    @ColumnInfo(name = "rule_key") val ruleKey: String,
    @ColumnInfo(name = "manual") val manual: Boolean,
    @ColumnInfo(name = "webhook") val webhook: Boolean,
    val stage: Int = QUEUED
) {
    companion object {
        const val QUEUED = 0
        const val STARTED = 1
        const val FINISHED = 2
    }
}
