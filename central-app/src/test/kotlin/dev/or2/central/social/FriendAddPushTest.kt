package dev.or2.central.social

import dev.or2.central.db.repositories.SessionRepository
import dev.or2.central.worldlink.WorldConnection
import dev.or2.central.worldlink.WorldConnectionRegistry
import dev.or2.central.worldlink.protocol.social.SocialPackets
import io.netty.buffer.ByteBuf
import io.netty.channel.embedded.EmbeddedChannel
import java.io.PrintWriter
import java.sql.Connection
import java.util.logging.Logger
import javax.sql.DataSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Alice (1) is online on world 10; Bob (2) is the friend. */
class FriendAddPushTest {
    private val repository = CentralSocialRepository(throwing())

    private class World(val service: SocialService, val channel: EmbeddedChannel) {
        fun frames(): Int {
            channel.runPendingTasks()
            var n = 0
            while (true) {
                val b = channel.readOutbound<ByteBuf>() ?: return n
                b.release()
                n++
            }
        }
    }

    private fun world(bobOnline: Boolean, bobFilter: Int): World {
        val graph = SocialGraphStore()
        graph.putCharacterName(1, "Alice", null)
        graph.putCharacterName(2, "Bob", null)
        graph.setPrivateChatFilter(2, bobFilter)
        val online = OnlinePresenceIndex()
        online.put(1, 10, 100L)
        if (bobOnline) online.put(2, 10, 200L)
        val registry = WorldConnectionRegistry()
        val channel = EmbeddedChannel()
        registry.attach(WorldConnection(worldId = 10, channel = channel, handshakeDone = true, subscribedForPush = true))
        val presence =
            SocialPresenceResolver(
                sessionRepository = SessionRepository(throwing()),
                repository = repository,
                onlineIndex = online,
                sessionTtlMillis = 60_000L,
                sessionWorldForCharacter = { _, _ -> null },
            )
        val service =
            SocialService(
                graph = graph,
                onlineIndex = online,
                persistence = SocialGraphPersistence(repository),
                repository = repository,
                presence = presence,
                registry = registry,
                
            )
        return World(service, channel)
    }

    private fun payload() = SocialPackets.NameActionPayload(1, "Bob")

    private fun added(bobOnline: Boolean, bobFilter: Int): Int {
        val w = world(bobOnline, bobFilter)
        assertTrue(w.service.handleFriendAdd(10, payload()) is SocialService.SocialReply.Ok)
        return w.frames()
    }

    @Test fun addOnlineFriendUpdatesList() = assertEquals(1, added(true, 0))

    @Test fun addOfflineFriendUpdatesList() = assertEquals(1, added(false, 0))

    @Test fun addOnlineFriendWithPrivateChatOnFriendsUpdatesList() = assertEquals(1, added(true, 1))

    @Test fun removedFriendIsNotSentBack() {
        val w = world(true, 0)
        w.service.handleFriendAdd(10, payload())
        w.frames()
        w.service.handleFriendDel(10, payload())
        assertEquals(0, w.frames())
    }

    private fun throwing(): DataSource =
        object : DataSource {
            override fun getConnection(): Connection = error("unused")
            override fun getConnection(username: String?, password: String?): Connection = error("unused")
            override fun getLogWriter(): PrintWriter? = null
            override fun setLogWriter(out: PrintWriter?) = Unit
            override fun setLoginTimeout(seconds: Int) = Unit
            override fun getLoginTimeout(): Int = 0
            override fun getParentLogger(): Logger = Logger.getGlobal()
            override fun <T : Any?> unwrap(iface: Class<T>?): T = error("unused")
            override fun isWrapperFor(iface: Class<*>?): Boolean = false
        }
}
