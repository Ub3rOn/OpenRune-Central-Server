package dev.or2.central.roles

import dev.or2.central.admin.AdminTestDb
import dev.or2.central.registration.RegistrationFailure
import java.sql.Connection
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.postgresql.PGConnection

private const val FORUM_ID = 7

private data class Handed(val discordUserId: Long?, val wanted: Set<Long>, val managed: Set<Long>, val previous: Long?)

private class RecordingApplier : DiscordRoleApplier {
    val applied = mutableListOf<Handed>()
    val enqueued = mutableListOf<Handed>()

    var outcome: DiscordApplyStatus? = null
    var broken: Long? = null
    var brokenAll = false

    override fun apply(discordUserId: Long?, wanted: Set<Long>, managed: Set<Long>, previousDiscordUserId: Long?): DiscordApplyStatus {
        check(!brokenAll && (broken == null || discordUserId != broken)) { "boom" }
        applied += Handed(discordUserId, wanted, managed, previousDiscordUserId)
        return outcomeFor(discordUserId)
    }

    override fun enqueue(
        discordUserId: Long?,
        wanted: Set<Long>,
        managed: Set<Long>,
        previousDiscordUserId: Long?,
        onDone: (DiscordApplyStatus) -> Unit,
    ) {
        check(!brokenAll && (broken == null || discordUserId != broken)) { "boom" }
        enqueued += Handed(discordUserId, wanted, managed, previousDiscordUserId)
        onDone(outcomeFor(discordUserId))
    }

    private fun outcomeFor(discordUserId: Long?) =
        outcome ?: if (discordUserId == null) DiscordApplyStatus.NOT_LINKED else DiscordApplyStatus.APPLIED

    override fun roles() = DiscordRoleList(available = true, roles = emptyList())
}

class RoleSyncServiceTest {
    private val applier = RecordingApplier()
    private val service = RoleSyncService(AdminTestDb.dataSource, applier)

    @BeforeTest fun reset() = AdminTestDb.reset()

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
        assertEquals(emptyList(), applier.applied)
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
        assertEquals(listOf(Handed(null, setOf(1L), setOf(1L, 2L), null)), applier.applied)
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

        val result =
            service.batch(
                RoleBatchRequest(
                    listOf("1", "2"),
                    listOf(RoleBatchAccount(FORUM_ID, "MOD", listOf("2")), RoleBatchAccount(99, "MOD", listOf("1"))),
                ),
            )

        assertEquals(RoleBatchResult(updated = 1, unknown = listOf(99), discordQueued = 1), result)
        assertEquals("MOD", AdminTestDb.rightsOf(id))
        assertEquals(listOf(Handed(111L, setOf(2L), setOf(1L, 2L), null)), applier.enqueued)
        assertEquals(emptyList(), applier.applied)
    }

    @Test
    fun `reapply hands over the unlinked discord user and clears it`() {
        val id = forumAccount()
        setDiscordId(id, "111")
        assertEquals(RoleResult("MOD", "applied"), service.set(FORUM_ID, request("MOD")))
        assertEquals("111", stored("applied_discord_id", id))

        setDiscordId(id, "")
        service.reapply(id)

        assertEquals(listOf(Handed(null, setOf(1L), setOf(1L, 2L), 111L)), applier.enqueued)
        assertEquals("null", stored("applied_discord_id", id))
    }

    @Test
    fun `BOT_OFFLINE leaves the applied discord id unchanged`() {
        val id = forumAccount()
        setDiscordId(id, "111")
        service.set(FORUM_ID, request("MOD"))

        for (failure in listOf(DiscordApplyStatus.BOT_OFFLINE, DiscordApplyStatus.FAILED)) {
            applier.outcome = failure
            setDiscordId(id, "222")
            assertEquals(RoleResult("MOD", failure.wire), service.set(FORUM_ID, request("MOD")))
            service.reapply(id)
            assertEquals("111", stored("applied_discord_id", id), failure.name)
        }

        applier.outcome = null
        service.reapply(id)
        assertEquals(111L, applier.enqueued.last().previous)
        assertEquals("222", stored("applied_discord_id", id))
    }

    @Test
    fun `a throwing applier does not fail the request`() {
        val id = forumAccount()
        setDiscordId(id, "111")
        applier.brokenAll = true

        assertEquals(RoleResult("MOD", "failed"), service.set(FORUM_ID, request("MOD")))
        val batch = RoleBatchRequest(emptyList(), listOf(RoleBatchAccount(FORUM_ID, "ADMIN", emptyList())))
        assertEquals(1, service.batch(batch).updated)

        assertEquals("ADMINISTRATOR", AdminTestDb.rightsOf(id))
        assertEquals("null", stored("applied_discord_id", id))
    }

    @Test
    fun `reapplyAll continues past a failing account`() {
        val first = forumAccount()
        setDiscordId(first, "111")
        setDiscordId(forumAccount(forumUserId = 8), "222")
        service.set(FORUM_ID, request("MOD"))
        service.set(8, request("MOD", wanted = listOf("2")))
        applier.broken = 111

        service.reapplyAll()

        assertEquals(listOf(222L), applier.enqueued.map { it.discordUserId })
    }

    @Test
    fun `reapplyForDiscordUser reapplies only that user`() {
        setDiscordId(forumAccount(), "111")
        setDiscordId(forumAccount(forumUserId = 8), "222")
        service.set(FORUM_ID, request("MOD"))
        service.set(8, request("MOD", wanted = listOf("2")))

        service.reapplyForDiscordUser(222)

        assertEquals(listOf(222L), applier.enqueued.map { it.discordUserId })
    }

    @Test
    fun `reapplyAll enqueues every stored row and nothing else`() {
        val first = forumAccount()
        forumAccount(forumUserId = 8)
        forumAccount(forumUserId = 9)
        service.set(FORUM_ID, request("MOD"))
        service.set(8, request("NONE", wanted = listOf("2")))

        service.reapplyAll()
        service.reapply(first + 2)

        assertEquals(setOf(setOf(1L), setOf(2L)), applier.enqueued.map { it.wanted }.toSet())
        assertEquals(2, applier.enqueued.size)
    }
}
