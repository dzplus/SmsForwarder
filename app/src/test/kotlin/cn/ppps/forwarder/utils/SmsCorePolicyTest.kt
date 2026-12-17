package cn.ppps.forwarder.utils

import cn.ppps.forwarder.database.entity.Rule
import cn.ppps.forwarder.database.entity.Sender
import org.junit.Assert.assertEquals
import org.junit.Test

class SmsCorePolicyTest {
    @Test fun onlySupportedChannelIdsRemain() {
        assertEquals(listOf(1, 3, 4, 5, 8, 15), (-1..20).filter(::isSmsChannel))
    }

    @Test fun backupSkipsRemovedChannelsAndPreservesOrder() {
        val retired = sender(2, TYPE_BARK)
        val email = sender(11, TYPE_EMAIL)
        val socket = sender(1, TYPE_SOCKET)
        val wrongSnapshot = email.copy(type = TYPE_BARK)
        val rules = listOf(
            rule(1, "sms", listOf(retired, wrongSnapshot, socket)),
            rule(2, "call", listOf(email)),
            rule(3, "sms", listOf(retired)),
            rule(4, "sms", emptyList()).copy(senderId = socket.id),
        )
        val result = ConfigBackup.supportedRules(rules, listOf(socket, retired, email))
        assertEquals(listOf(1L, 4L), result.map { it.id })
        assertEquals(listOf(11L, 1L), result.map { it.senderId })
        assertEquals(listOf(email, socket), result[0].senderList)
        assertEquals(listOf(socket), result[1].senderList)
    }

    private fun sender(id: Long, type: Int): Sender = Sender(id = id, name = "Test", type = type, jsonSetting = "{}")
    private fun rule(id: Long, type: String, senders: List<Sender>): Rule =
        Rule(id, type, "transpond_all", "is", "", senderId = senders.firstOrNull()?.id ?: 0, senderList = senders)
}
