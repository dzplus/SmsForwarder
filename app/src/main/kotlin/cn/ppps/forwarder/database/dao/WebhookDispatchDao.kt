package cn.ppps.forwarder.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import cn.ppps.forwarder.database.entity.WebhookDispatch

@Dao
interface WebhookDispatchDao {
    @Query("SELECT * FROM WebhookDispatch WHERE `key` = :key")
    fun find(key: String): WebhookDispatch?

    @Query("SELECT `key` FROM WebhookDispatch WHERE stage IN (0, 1)")
    fun unfinishedKeys(): List<String>

    @Query("SELECT COUNT(*) FROM WebhookDispatch WHERE log_id = :logId AND stage IN (0, 1)")
    fun activeForLog(logId: Long): Int

    @Query("SELECT COUNT(*) FROM WebhookDispatch WHERE log_id = :logId AND webhook=1")
    fun managedForLog(logId: Long): Int

    @Insert
    fun insert(dispatch: WebhookDispatch)

    @Query("UPDATE WebhookDispatch SET stage = :to WHERE `key` = :key AND stage = :from")
    fun transition(key: String, from: Int, to: Int): Int
}
