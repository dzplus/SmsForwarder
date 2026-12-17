package cn.ppps.forwarder.database.dao

import androidx.paging.PagingSource
import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.Transaction
import androidx.room.Update
import androidx.sqlite.db.SupportSQLiteQuery
import cn.ppps.forwarder.database.entity.Logs
import cn.ppps.forwarder.database.entity.LogsAndRuleAndSender
import io.reactivex.Completable
import io.reactivex.Single

@Dao
interface LogsDao {

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(logs: Logs): Long

    @Delete
    fun delete(logs: Logs): Completable

    @Query("DELETE FROM Logs where id=:id")
    fun delete(id: Long)

    @Query("DELETE FROM Logs where type=:type")
    fun deleteAll(type: String): Completable

    @Query("DELETE FROM Logs")
    fun deleteAll()

    @Update
    fun update(logs: Logs): Completable

    @Query(
        "UPDATE Logs SET forward_status=:status" +
                ",forward_response=CASE WHEN (trim(forward_response) = '' or trim(forward_response) = 'ok')" +
                " THEN :response" +
                " ELSE forward_response || '\n--------------------\n' || :response" +
                " END" +
                " where id=:id"
    )
    fun updateStatus(id: Long, status: Int, response: String): Int

    @Query(
        "UPDATE Logs SET forward_response=CASE WHEN (trim(forward_response) = '' or trim(forward_response) = 'ok')" +
                " THEN :response" +
                " ELSE forward_response || '\n' || :response" +
                " END" +
                " where id=:id"
    )
    fun updateResponse(id: Long, response: String): Int

    @Query("SELECT * FROM Logs where id=:id")
    fun get(id: Long): Single<Logs>

    @Transaction
    @Query("SELECT * FROM Logs where id=:id")
    fun getOne(id: Long): LogsAndRuleAndSender

    @Transaction
    @Query("SELECT * FROM Logs WHERE id = :id")
    fun findOne(id: Long): LogsAndRuleAndSender?

    // Legacy/simple transports can complete normally, but cannot overwrite a managed Webhook.
    @Query("UPDATE Logs SET forward_status=:status, forward_response=" +
        "CASE WHEN trim(forward_response) IN ('', 'ok') THEN :summary " +
        "ELSE forward_response || '\n--------------------\n' || :summary END " +
        "WHERE id=:id AND NOT EXISTS " +
        "(SELECT 1 FROM WebhookDispatch WHERE log_id=:id AND webhook=1)")
    fun finishLegacy(id: Long, status: Int, summary: String): Int

    @Query("UPDATE Logs SET forward_status=1 WHERE id=:id")
    fun markWebhookPending(id: Long): Int

    @Query(
        "UPDATE Logs SET forward_status=:status, forward_response=" +
            "CASE WHEN trim(forward_response) IN ('', 'ok') THEN :summary " +
            "ELSE forward_response || '\n--------------------\n' || :summary END " +
            "WHERE id=:id AND forward_status=1"
    )
    fun finishWebhook(id: Long, status: Int, summary: String): Int

    @Query("SELECT count(*) FROM Logs where type=:type and forward_status=:forwardStatus")
    fun count(type: String, forwardStatus: Int): Single<Int>

    @Transaction
    @Query("SELECT * FROM Logs WHERE type = :type ORDER BY id DESC")
    fun pagingSource(type: String): PagingSource<Int, LogsAndRuleAndSender>

    @Transaction
    @RawQuery(observedEntities = [Logs::class])
    fun getLogsRaw(query: SupportSQLiteQuery): List<Logs>
}