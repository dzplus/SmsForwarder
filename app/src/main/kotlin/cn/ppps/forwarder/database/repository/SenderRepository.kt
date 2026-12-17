package cn.ppps.forwarder.database.repository

import androidx.annotation.WorkerThread
import androidx.sqlite.db.SimpleSQLiteQuery
import cn.ppps.forwarder.database.dao.SenderDao
import cn.ppps.forwarder.database.entity.Sender
import cn.ppps.forwarder.utils.isSmsChannel
import io.reactivex.Single
import kotlinx.coroutines.flow.Flow

class SenderRepository(private val senderDao: SenderDao) {

    private var listener: Listener? = null

    @WorkerThread
    fun insert(sender: Sender) = senderDao.insert(sender)

    @WorkerThread
    fun delete(id: Long) {
        listener?.onDelete(id)
        senderDao.delete(id)
    }

    fun deleteAll() = senderDao.deleteAll()

    fun update(sender: Sender) = senderDao.update(sender)

    fun updateStatusByIds(ids: List<Long>, status: Int) = senderDao.updateStatusByIds(ids, status)

    fun get(id: Long) = senderDao.get(id)

    fun getOne(id: Long) = senderDao.getOne(id)

    fun getByIds(ids: List<Long>): List<Sender> {
        val senders = senderDao.getByIds(ids).associateBy { it.id }
        return ids.mapNotNull(senders::get)
    }

    fun getAllNonCache(): List<Sender> {
        val query = SimpleSQLiteQuery("SELECT * FROM Sender ORDER BY id ASC")
        return senderDao.getAllRaw(query)
    }

    fun getAll(): Single<List<Sender>> = senderDao.getAll().map { senders -> senders.filter { isSmsChannel(it.type) } }

    val count: Flow<Long> = senderDao.getOnCount()

}