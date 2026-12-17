package cn.ppps.forwarder.database.ext

import androidx.room.TypeConverter
import cn.ppps.forwarder.core.Core
import cn.ppps.forwarder.database.entity.Sender
import cn.ppps.forwarder.utils.isSmsChannel

class ConvertersSenderList {

    @TypeConverter
    fun stringToObject(value: String): List<Sender> {
        val ids = value.split(",").mapNotNull { it.trim().toLongOrNull() }
        return if (ids.isEmpty()) emptyList() else Core.sender.getByIds(ids).filter { isSmsChannel(it.type) }
    }

    @TypeConverter
    fun objectToString(list: List<Sender>): String {
        return list.joinToString(",") { it.id.toString() }
    }
}