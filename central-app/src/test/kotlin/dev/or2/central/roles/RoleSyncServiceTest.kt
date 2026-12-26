package dev.or2.central.roles

import dev.or2.central.admin.AdminTestDb
import dev.or2.central.registration.RegistrationFailure
import java.sql.Connection
import dev.or2.central.discord.DiscordRoleSync.Companion.desiredRoles
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.postgresql.PGConnection

private const val FORUM_ID = 7

/** Keeps the roles every Discord user holds, like the guild would. */
private class FakeDiscord : DiscordRoleApplier {
    val held = ConcurrentHashMap<Long, Set<Long>>()
    val users = CopyOnWriteArrayList<Long>()
    val nicknames = ConcurrentHashMap<Long, NicknameTarget>()
    val failing = ConcurrentHashMap<Long, DiscordApplyStatus>()

    @Volatile private var gate: CountDownLatch? = null
    private var entered = CountDownLatch(1)

    /** The next call waits after it was handed its roles, until [release]. */
    fun block() {
        entered = CountDownLatch(1)
        gate = CountDownLatch(1)
    }

    fun awaitBlocked() = check(entered.await(5, TimeUnit.SECONDS))

    fun release() = checkNotNull(gate).countDown()

    override fun applyToUser(
        discordUserId: Long,
        wanted: Set<Long>,
        managed: Set<Long>,
        nickname: NicknameTarget,
    ): DiscordApplyStatus {
        gate?.let {
            entered.countDown()
            check(it.await(5, TimeUnit.SECONDS))
        }
        users += discordUserId
        nicknames[discordUserId] = nickname
        failing[discordUserId]?.let { return it }
        held[discordUserId] = desiredRoles(held[discordUserId].orEmpty(), wanted, managed, setOf(1L, 2L, 3L, 9L))
        return DiscordApplyStatus.APPLIED
    }

    override fun roles() = DiscordRoleList(available = true, roles = emptyList())
}

class RoleSyncServiceTest {
    private val applier = FakeDiscord()
    private val retries = CopyOnWriteArrayList<Pair<Long, Runnable>>()
    private val service =
        RoleSyncService(AdminTestDb.dataSource, applier, retryLater = { minutes, task -> retries += minutes to task })

    @BeforeTest fun reset() = AdminTestDb.reset()

    @AfterTest fun drain() = service.awaitIdle()

    private fun link(accountId: Long, discordId: String) {
        setDiscordId(accountId, discordId)
        service.reapply(accountId)
    }

    private fun linkedAccount(discordId: String, forumUserId: Int = FORUM_ID, wanted: String = "1"): Long {
        val id = forumAccount(forumUserId = forumUserId)
        setDiscordId(id, discordId)
        service.set(forumUserId, request("MOD", wanted = listOf(wanted)))
        return id
    }

    private fun forumAccount(rights: String = "", forumUserId: Int = FORUM_ID): Long {
        val id = AdminTestDb.insertAccount("Player $forumUserId", "x", rights)
        AdminTestDb.scalarLong("UPDATE accounts SET forum_user_id = ? WHERE id = ? RETURNING id", forumUserId, id)
        return id
    }

    private fun setDiscordId(accountId: Long, discordId: String) {
        AdminTestDb.scalarLong("UPDATE accounts SET discord_id = ? WHERE id = ? RETURNING id", discordId, accountId)
    }

    private fun request(rank: String, wanted: List<String> = listOf("1"), managed: List<String> = listOf("1", "2")) =
        RoleRequest(rank, wanted, managed)

    private fun stored(column: String, accountId: Long): String =
        AdminTestDb.scalarString(
            "SELECT coalesce($column::text, 'null') FROM account_discord_roles WHERE account_id = ?",
            accountId,
        )

    private fun storedRows() = AdminTestDb.scalarLong("SELECT count(*) FROM account_discord_roles")

    private fun failureOf(block: () -> Unit) = assertFailsWith<RegistrationFailure> { block() }.let { it.status to it.code }

    private fun kicksDuring(block: () -> Unit): List<String> =
        AdminTestDb.dataSource.connection.use { conn: Connection ->
            conn.createStatement().use { it.execute("LISTEN punishment_kick_events") }
            block()
            conn.unwrap(PGConnection::class.java).getNotifications(500).orEmpty().map { it.parameter }
        }

    private fun namedAccount(name: String, forumUserId: Int = FORUM_ID, rank: String = "NONE"): Long {
        val id = forumAccount(forumUserId = forumUserId)
        AdminTestDb.insertCharacter(id, name)
        service.set(forumUserId, request(rank))
        return id
    }

    @Test
    fun `linked user gets the game name`() {
        val id = namedAccount("Jeroen G")
        AdminTestDb.insertCharacter(id, "Second")

        link(id, "111")
        service.awaitIdle()

        assertEquals(NicknameTarget("Jeroen G", emptySet()), applier.nicknames[111])
    }

    @Test
    fun `relink clears the old user only by name`() {
        val id = namedAccount("Jeroen G")
        link(id, "111")
        service.awaitIdle()

        link(id, "222")
        service.awaitIdle()

        assertEquals(NicknameTarget("Jeroen G", emptySet()), applier.nicknames[222])
        assertEquals(NicknameTarget(null, setOf("Jeroen G")), applier.nicknames[111])
    }

    @Test
    fun `highest rank names a shared Discord user`() {
        val player = namedAccount("Player")
        val mod = namedAccount("Modder", forumUserId = 8, rank = "MOD")
        link(player, "111")
        link(mod, "111")
        service.awaitIdle()

        assertEquals("Modder", applier.nicknames[111]?.name)

        service.set(FORUM_ID, request("MOD"))
        service.awaitIdle()

        assertEquals("Player", applier.nicknames[111]?.name)
    }

    @Test
    fun `account without character sets no name`() {
        linkedAccount("111")
        service.awaitIdle()

        assertEquals(NicknameTarget.NONE, applier.nicknames[111])
        assertEquals(setOf(1L), applier.held[111])
    }

    @Test
    fun `set refuses OWNER and unknown ranks`() {
        val id = forumAccount("MOD")
        for (rank in listOf("OWNER", "PLAYER", "DEV", "mod", "")) {
            assertEquals(400 to "invalid_rank", failureOf { service.set(FORUM_ID, request(rank)) }, rank)
        }
        assertEquals("MOD", AdminTestDb.rightsOf(id))
        assertEquals(0, storedRows())
    }

    @Test
    fun `set refuses wanted roles outside managed`() {
        forumAccount()
        val refused =
            listOf(
                request("MOD", wanted = listOf("3")),
                request("MOD", wanted = listOf("x"), managed = listOf("x")),
                request("MOD", wanted = emptyList(), managed = listOf("-1")),
                request("MOD", wanted = emptyList(), managed = listOf("99999999999999999999")),
            )
        for (bad in refused) {
            assertEquals(400 to "invalid_roles", failureOf { service.set(FORUM_ID, bad) }, bad.toString())
        }
        assertEquals(0, storedRows())
        assertEquals(emptyList(), applier.users)
    }

    @Test
    fun `set on unknown forum user`() {
        assertEquals(404 to "unknown_account", failureOf { service.set(99, request("MOD")) })
    }

    @Test
    fun `set MOD stores rights and roles`() {
        val id = forumAccount()

        assertEquals(RoleResult("MOD", "not_linked"), service.set(FORUM_ID, request("MOD")))

        assertEquals("MOD", AdminTestDb.rightsOf(id))
        assertEquals("{1}", stored("wanted", id))
        assertEquals("{1,2}", stored("managed", id))
        assertEquals("null", stored("applied_discord_id", id))
        assertEquals(emptyList(), applier.users)
    }

    @Test
    fun `set keeps OWNER`() {
        val id = forumAccount("ADMINISTRATOR,OWNER")

        val kicks = kicksDuring { service.set(FORUM_ID, request("NONE")) }

        assertEquals("ADMINISTRATOR,OWNER", AdminTestDb.rightsOf(id))
        assertEquals(emptyList(), kicks)
    }

    @Test
    fun `demotion kicks once`() {
        val id = forumAccount()
        service.set(FORUM_ID, request("MOD"))

        val kicks = kicksDuring { service.set(FORUM_ID, request("NONE")) }
        assertEquals(listOf("""{"account_id" : "$id", "character_id" : 0}"""), kicks)

        assertEquals(emptyList(), kicksDuring { service.set(FORUM_ID, request("NONE")) })
        assertEquals("", AdminTestDb.rightsOf(id))
    }

    @Test
    fun `promotion does not kick`() {
        val id = forumAccount("DEV")

        val kicks =
            kicksDuring {
                service.set(FORUM_ID, request("MOD"))
                service.set(FORUM_ID, request("ADMIN"))
                service.set(FORUM_ID, request("ADMIN"))
            }

        assertEquals(emptyList(), kicks)
        assertEquals("ADMINISTRATOR,DEV", AdminTestDb.rightsOf(id))
    }

    @Test
    fun `batch over 100 accounts`() {
        val accounts = (1..101).map { RoleBatchAccount(it, "NONE", emptyList()) }

        assertEquals(400 to "batch_too_large", failureOf { service.batch(RoleBatchRequest(emptyList(), accounts)) })
    }

    @Test
    fun `batch with one bad entry changes nothing`() {
        val id = forumAccount()
        val good = RoleBatchAccount(FORUM_ID, "MOD", emptyList())

        val badRank = RoleBatchRequest(emptyList(), listOf(good, RoleBatchAccount(8, "OWNER", emptyList())))
        assertEquals(400 to "invalid_rank", failureOf { service.batch(badRank) })
        val badRoles = RoleBatchRequest(listOf("1"), listOf(good, RoleBatchAccount(8, "NONE", listOf("2"))))
        assertEquals(400 to "invalid_roles", failureOf { service.batch(badRoles) })

        assertEquals("", AdminTestDb.rightsOf(id))
        assertEquals(0, storedRows())
    }

    @Test
    fun `batch skips unknown and queues discord`() {
        val id = forumAccount()
        setDiscordId(id, "111")
        forumAccount(forumUserId = 8)

        val result =
            service.batch(
                RoleBatchRequest(
                    listOf("1", "2"),
                    listOf(
                        RoleBatchAccount(FORUM_ID, "MOD", listOf("2")),
                        RoleBatchAccount(8, "NONE", listOf("1")),
                        RoleBatchAccount(99, "MOD", listOf("1")),
                    ),
                ),
            )
        service.awaitIdle()

        assertEquals(RoleBatchResult(updated = 2, unknown = listOf(99), discordQueued = 1), result)
        assertEquals("MOD", AdminTestDb.rightsOf(id))
        assertEquals(mapOf(111L to setOf(2L)), applier.held.toMap())
        assertEquals("111", stored("applied_discord_id", id))
    }

    @Test
    fun `unlinking strips the old user`() {
        applier.held[111] = setOf(9L)
        val id = linkedAccount("111")
        assertEquals(setOf(1L, 9L), applier.held[111])
        assertEquals("111", stored("applied_discord_id", id))

        link(id, "")
        service.awaitIdle()

        assertEquals(setOf(9L), applier.held[111])
        assertEquals("null", stored("applied_discord_id", id))
    }

    @Test
    fun `set for an unlinked account still cleans up the old user`() {
        val id = linkedAccount("111")
        setDiscordId(id, "")

        assertEquals(RoleResult("MOD", "not_linked"), service.set(FORUM_ID, request("MOD")))
        service.awaitIdle()

        assertEquals(emptySet(), applier.held[111])
    }

    @Test
    fun `accounts sharing a Discord user get the union`() {
        val first = linkedAccount("111")
        val second = linkedAccount("111", forumUserId = 8, wanted = "2")
        assertEquals(setOf(1L, 2L), applier.held[111])

        link(first, "")
        service.awaitIdle()

        assertEquals(setOf(2L), applier.held[111])
        assertEquals("null", stored("applied_discord_id", first))
        assertEquals("111", stored("applied_discord_id", second))
    }

    @Test
    fun `a waiting job cannot restore a removed role`() {
        val impatient = RoleSyncService(AdminTestDb.dataSource, applier, waitMillis = 50)
        val id = linkedAccount("111")
        applier.block()
        impatient.reapply(id)
        applier.awaitBlocked()

        impatient.reapply(id)
        val result = impatient.set(FORUM_ID, request("NONE", wanted = emptyList()))
        applier.release()
        impatient.awaitIdle()

        assertEquals(RoleResult("NONE", "queued"), result)
        assertEquals(emptySet(), applier.held[111])
    }

    @Test
    fun `relink and unlink before any job ran leaves nobody with roles`() {
        val other = linkedAccount("333", forumUserId = 8)
        val id = linkedAccount("111")
        applier.block()
        service.reapply(other)
        applier.awaitBlocked()

        link(id, "222")
        link(id, "")
        applier.release()
        service.awaitIdle()

        assertEquals(emptySet(), applier.held[111])
        assertEquals(emptySet(), applier.held[222].orEmpty())
        assertEquals("null", stored("applied_discord_id", id))
    }

    @Test
    fun `unlinking while the new user is being synced cleans it up`() {
        val id = linkedAccount("111")
        setDiscordId(id, "")
        setDiscordId(id, "222")
        applier.block()
        service.reapplyForDiscordUser(222)
        applier.awaitBlocked()

        link(id, "")
        applier.release()
        service.awaitIdle()

        assertEquals(emptySet(), applier.held[111])
        assertEquals(emptySet(), applier.held[222])
        assertEquals("null", stored("applied_discord_id", id))
    }

    @Test
    fun `swapped links are both synced`() {
        val first = linkedAccount("111")
        val second = linkedAccount("222", forumUserId = 8, wanted = "2")
        setDiscordId(first, "222")
        setDiscordId(second, "111")

        service.reapply(first)
        service.awaitIdle()

        assertEquals(setOf(2L), applier.held[111])
        assertEquals(setOf(1L), applier.held[222])
        assertEquals("222", stored("applied_discord_id", first))
        assertEquals("111", stored("applied_discord_id", second))
    }

    @Test
    fun `BOT_OFFLINE leaves the applied discord id unchanged`() {
        val id = linkedAccount("111")

        for (failure in listOf(DiscordApplyStatus.BOT_OFFLINE, DiscordApplyStatus.FAILED)) {
            applier.failing[222] = failure
            setDiscordId(id, "222")
            assertEquals(RoleResult("MOD", failure.wire), service.set(FORUM_ID, request("MOD")))
            service.awaitIdle()
            assertEquals("111", stored("applied_discord_id", id), failure.name)
        }

        applier.failing.clear()
        service.reapply(id)
        service.awaitIdle()
        assertEquals("222", stored("applied_discord_id", id))
        assertEquals(emptySet(), applier.held[111])
    }

    @Test
    fun `a failing old user blocks the new one`() {
        val id = linkedAccount("111")
        applier.failing[111] = DiscordApplyStatus.FAILED

        setDiscordId(id, "222")
        assertEquals(RoleResult("MOD", "failed"), service.set(FORUM_ID, request("MOD")))
        service.awaitIdle()

        assertEquals(null, applier.held[222])
        assertEquals("111", stored("applied_discord_id", id))
    }

    @Test
    fun `a role dropped from the mapping is removed even when a second save lands first`() {
        val other = linkedAccount("333", forumUserId = 8)
        val id = linkedAccount("111", wanted = "2")
        applier.block()
        service.reapply(other)
        applier.awaitBlocked()

        val batch = RoleBatchRequest(listOf("1"), listOf(RoleBatchAccount(FORUM_ID, "MOD", listOf("1"))))
        service.batch(batch)
        service.batch(batch)
        assertEquals("{2}", stored("strip_roles", id))
        applier.release()
        service.awaitIdle()

        assertEquals(setOf(1L), applier.held[111])
        assertEquals("{}", stored("strip_roles", id))
    }

    @Test
    fun `dropped roles are kept until Discord could be updated`() {
        val id = linkedAccount("111", wanted = "2")

        for (failure in listOf(DiscordApplyStatus.BOT_OFFLINE, DiscordApplyStatus.FAILED)) {
            applier.failing[111] = failure
            service.set(FORUM_ID, request("MOD", wanted = emptyList(), managed = listOf("1")))
            service.awaitIdle()
            assertEquals("{2}", stored("strip_roles", id), failure.name)
        }

        applier.failing[111] = DiscordApplyStatus.NOT_IN_GUILD
        service.reapply(id)
        service.awaitIdle()
        assertEquals("{}", stored("strip_roles", id))
    }

    @Test
    fun `a role dropped while a job runs stays to be stripped`() {
        val id = linkedAccount("111", wanted = "2")
        applier.block()
        service.reapply(id)
        applier.awaitBlocked()

        service.batch(RoleBatchRequest(listOf("1"), listOf(RoleBatchAccount(FORUM_ID, "MOD", emptyList()))))
        applier.release()
        service.awaitIdle()

        assertEquals(emptySet(), applier.held[111])
        assertEquals("{}", stored("strip_roles", id))
    }

    private fun fireRetry() {
        retries.last().second.run()
        service.awaitIdle()
    }

    private fun retryDelays() = retries.map { it.first }

    @Test
    fun `a failed sync is retried with backoff until it succeeds`() {
        val id = linkedAccount("111")
        applier.failing[111] = DiscordApplyStatus.FAILED
        service.set(FORUM_ID, request("NONE", wanted = emptyList()))
        service.awaitIdle()

        repeat(5) { fireRetry() }
        assertEquals(listOf(1L, 5L, 15L, 60L, 60L, 60L), retryDelays())
        assertEquals(setOf(1L), applier.held[111])

        applier.failing.clear()
        fireRetry()
        assertEquals(emptySet(), applier.held[111])
        assertEquals("111", stored("applied_discord_id", id))
        assertEquals(6, retries.size)
    }

    @Test
    fun `a success resets the backoff and cancels the waiting retry`() {
        val id = linkedAccount("111")
        applier.failing[111] = DiscordApplyStatus.FAILED
        service.reapply(id)
        service.awaitIdle()
        fireRetry()

        applier.failing[111] = DiscordApplyStatus.NOT_IN_GUILD
        service.reapply(id)
        service.awaitIdle()
        applier.users.clear()
        fireRetry()
        assertEquals(emptyList(), applier.users.toList())

        applier.failing[111] = DiscordApplyStatus.FAILED
        service.reapply(id)
        service.awaitIdle()
        assertEquals(listOf(1L, 5L, 1L), retryDelays())
    }

    @Test
    fun `other syncs of a failing user run at once and add no retry`() {
        val id = linkedAccount("111")
        applier.failing[111] = DiscordApplyStatus.FAILED
        applier.users.clear()

        repeat(3) {
            service.reapply(id)
            service.awaitIdle()
        }

        assertEquals(3, applier.users.size)
        assertEquals(listOf(1L), retryDelays())
    }

    @Test
    fun `an offline bot is not retried`() {
        applier.failing[111] = DiscordApplyStatus.BOT_OFFLINE

        linkedAccount("111")
        service.awaitIdle()

        assertEquals(emptyList(), retryDelays())
    }

    @Test
    fun `a role dropped while no Discord user was linked is not stripped later`() {
        val id = forumAccount()
        service.set(FORUM_ID, request("MOD", wanted = listOf("2")))
        service.set(FORUM_ID, request("MOD", wanted = emptyList(), managed = listOf("1")))
        assertEquals("{}", stored("strip_roles", id))

        applier.held[111] = setOf(2L)
        link(id, "111")
        service.awaitIdle()

        assertEquals(setOf(2L), applier.held[111])
    }

    @Test
    fun `reapplyAll continues past a failing account`() {
        val broken = linkedAccount("111")
        linkedAccount("222", forumUserId = 8, wanted = "2")
        AdminTestDb.scalarLong(
            "UPDATE account_discord_roles SET wanted = '{x}' WHERE account_id = ? RETURNING account_id",
            broken,
        )
        applier.users.clear()

        service.reapplyAll()
        service.awaitIdle()

        assertEquals(listOf(222L), applier.users.toList())
    }

    @Test
    fun `reapplyAll syncs every linked and previously applied user once`() {
        linkedAccount("111")
        setDiscordId(linkedAccount("111", forumUserId = 8), "222")
        forumAccount(forumUserId = 9)
        applier.users.clear()

        service.reapplyAll()
        service.awaitIdle()

        assertEquals(setOf(111L, 222L), applier.users.toSet())
    }
}
