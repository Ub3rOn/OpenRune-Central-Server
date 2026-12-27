package dev.or2.central.discord

import dev.or2.central.admin.AdminTestDb
import dev.or2.central.db.repositories.SessionRepository
import dev.or2.central.notify.NotifyBroadcaster
import dev.or2.central.notify.handlers.AccountDiscordIdNotifyHandler
import dev.or2.central.registration.RegistrationFailure
import dev.or2.central.roles.DiscordApplyStatus
import dev.or2.central.roles.DiscordRoleApplier
import dev.or2.central.roles.DiscordRoleList
import dev.or2.central.roles.NicknameTarget
import dev.or2.central.roles.RoleRequest
import dev.or2.central.roles.RoleSyncService
import dev.or2.central.social.CentralSocialRepository
import dev.or2.central.social.OnlinePresenceIndex
import dev.or2.central.social.SocialGraphPersistence
import dev.or2.central.social.SocialGraphStore
import dev.or2.central.social.SocialPresenceResolver
import dev.or2.central.social.SocialService
import dev.or2.central.worldlink.WorldConnectionRegistry
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.postgresql.PGConnection

private const val DISCORD_ID = "197046182801965057"
private const val OTHER_ID = "281474976710656001"

class DiscordAccountLinksTest {
    private val links = DiscordAccountLinks(AdminTestDb.dataSource)

    @BeforeTest fun reset() = AdminTestDb.reset()

    private fun forumAccount(forumUserId: Int): Long {
        val id = AdminTestDb.insertAccount("Player $forumUserId", "x", "")
        AdminTestDb.scalarLong("UPDATE accounts SET forum_user_id = ? WHERE id = ? RETURNING id", forumUserId, id)
        return id
    }

    private fun discordId(accountId: Long): String =
        AdminTestDb.scalarString("SELECT coalesce(discord_id, 'null') FROM accounts WHERE id = ?", accountId)

    private fun failureOf(block: () -> Unit) = assertFailsWith<RegistrationFailure> { block() }.let { it.status to it.code }

    @Test
    fun `links a forum account`() {
        val id = forumAccount(1)

        links.link(1, DISCORD_ID)

        assertEquals(DISCORD_ID, discordId(id))
    }

    @Test
    fun `linking the same id twice is fine`() {
        val id = forumAccount(1)

        links.link(1, DISCORD_ID)
        links.link(1, DISCORD_ID)

        assertEquals(DISCORD_ID, discordId(id))
    }

    @Test
    fun `second account with the same id gets discord_in_use`() {
        val first = forumAccount(1)
        val second = forumAccount(2)
        links.link(1, DISCORD_ID)

        assertEquals(409 to "discord_in_use", failureOf { links.link(2, DISCORD_ID) })

        assertEquals(DISCORD_ID, discordId(first))
        assertEquals("null", discordId(second))
    }

    @Test
    fun `relinking replaces the old id`() {
        val id = forumAccount(1)
        forumAccount(2)
        links.link(1, DISCORD_ID)

        links.link(1, OTHER_ID)

        assertEquals(OTHER_ID, discordId(id))
        links.link(2, DISCORD_ID)
    }

    @Test
    fun `unlink clears the id`() {
        val id = forumAccount(1)
        links.link(1, DISCORD_ID)

        links.unlink(1)

        assertEquals("null", discordId(id))
    }

    @Test
    fun `unlink without link succeeds`() {
        val id = forumAccount(1)

        links.unlink(1)

        assertEquals("null", discordId(id))
    }

    @Test
    fun `unknown forum user is not_found`() {
        assertEquals(404 to "not_found", failureOf { links.link(99, DISCORD_ID) })
        assertEquals(404 to "not_found", failureOf { links.unlink(99) })
    }

    @Test
    fun `bad id is invalid_request`() {
        val id = forumAccount(1)

        for (bad in listOf("abc", "123", "1".repeat(21), "", " $DISCORD_ID")) {
            assertEquals(400 to "invalid_request", failureOf { links.link(1, bad) }, bad)
        }

        assertEquals("null", discordId(id))
    }

    @Test
    fun `concurrent links of one id leave exactly one owner`() {
        val pool = Executors.newFixedThreadPool(2)
        try {
            repeat(10) { round ->
                reset()
                forumAccount(1)
                forumAccount(2)
                val start = CountDownLatch(1)
                val attempts =
                    listOf(1, 2).map { forumUserId ->
                        pool.submit<Result<Unit>> {
                            start.await()
                            runCatching { links.link(forumUserId, DISCORD_ID) }
                        }
                    }
                start.countDown()
                val results = attempts.map { it.get(10, TimeUnit.SECONDS) }

                assertEquals(1, results.count { it.isSuccess }, "round $round")
                val refused = results.mapNotNull { it.exceptionOrNull() as? RegistrationFailure }
                assertEquals(listOf(409 to "discord_in_use"), refused.map { it.status to it.code })
                assertEquals(1, AdminTestDb.scalarLong("SELECT count(*) FROM accounts WHERE discord_id IS NOT NULL"))
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `link, relink and unlink each reapply the roles`() {
        val applied = CopyOnWriteArrayList<Long>()
        val roleSync =
            RoleSyncService(
                AdminTestDb.dataSource,
                object : DiscordRoleApplier {
                    override fun applyToUser(
                        discordUserId: Long,
                        wanted: Set<Long>,
                        managed: Set<Long>,
                        nickname: NicknameTarget,
                    ): DiscordApplyStatus {
                        applied += discordUserId
                        return DiscordApplyStatus.APPLIED
                    }

                    override fun roles() = DiscordRoleList(available = true, roles = emptyList())
                },
            )
        val handler = AccountDiscordIdNotifyHandler(broadcaster(), roleSync)
        forumAccount(1)
        roleSync.set(1, RoleRequest("NONE", emptyList(), emptyList()))

        fun appliedAfter(change: () -> Unit): Set<Long> {
            applied.clear()
            AdminTestDb.dataSource.connection.use { conn ->
                conn.createStatement().use { it.execute("LISTEN account_discord_id_events") }
                change()
                val events = conn.unwrap(PGConnection::class.java).getNotifications(2_000).orEmpty()
                events.forEach { handler.handle(it.parameter) }
            }
            roleSync.awaitIdle()
            return applied.toSet()
        }

        assertEquals(setOf(DISCORD_ID.toLong()), appliedAfter { links.link(1, DISCORD_ID) })
        assertEquals(setOf(DISCORD_ID.toLong(), OTHER_ID.toLong()), appliedAfter { links.link(1, OTHER_ID) })
        assertEquals(setOf(OTHER_ID.toLong()), appliedAfter { links.unlink(1) })
    }

    private fun broadcaster(): NotifyBroadcaster {
        val sessions = SessionRepository(AdminTestDb.dataSource)
        val social = CentralSocialRepository(AdminTestDb.dataSource)
        val online = OnlinePresenceIndex()
        val registry = WorldConnectionRegistry()
        val socialService =
            SocialService(
                SocialGraphStore(),
                online,
                SocialGraphPersistence(social),
                social,
                SocialPresenceResolver(sessions, social, online, 60_000L),
                registry,
            )
        return NotifyBroadcaster(registry, sessions, socialService, null)
    }
}
