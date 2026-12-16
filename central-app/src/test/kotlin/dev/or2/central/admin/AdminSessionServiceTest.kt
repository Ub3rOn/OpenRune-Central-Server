package dev.or2.central.admin

import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class AdminSessionServiceTest {
    private var now = 1_700_000_000_000L
    private val service = AdminSessionService(AdminTestDb.dataSource) { now }
    private val minute = 60_000L

    @BeforeTest fun reset() = AdminTestDb.reset()

    private fun account(rights: String = "ADMINISTRATOR") = AdminTestDb.insertAccount("Staff", "x", rights)

    @Test
    fun resolvesFreshSession() {
        val id = account()
        val token = service.create(id, "1.2.3.4", "ua")
        val principal = assertNotNull(service.resolve(token))
        assertEquals(id, principal.accountId)
        assertEquals(AdminRank.ADMIN, principal.rank)
        assertEquals("Staff", principal.username)
    }

    @Test
    fun unknownTokenIsNull() = assertNull(service.resolve("nope"))

    @Test
    fun idleSessionExpiresAfter60Minutes() {
        val token = service.create(account(), null, null)
        now += 60 * minute + 1
        assertNull(service.resolve(token))
    }

    @Test
    fun touchKeepsSessionAlive() {
        val token = service.create(account(), null, null)
        now += 59 * minute
        assertNotNull(service.resolve(token))
        now += 59 * minute
        assertNotNull(service.resolve(token))
    }

    @Test
    fun hardLimitAt12Hours() {
        val token = service.create(account(), null, null)
        repeat(24) {
            now += 30 * minute
            assertNotNull(service.resolve(token), "at step $it")
        }
        now += 1
        assertNull(service.resolve(token))
    }

    @Test
    fun demotedToPlayerLosesSession() {
        val id = account()
        val token = service.create(id, null, null)
        AdminTestDb.scalarLong("UPDATE accounts SET rights = '' WHERE id = ? RETURNING id", id)
        assertNull(service.resolve(token))
        assertEquals(0, AdminTestDb.scalarLong("SELECT count(*) FROM admin_sessions"))
    }

    @Test
    fun bannedLosesSession() {
        val id = account()
        val token = service.create(id, null, null)
        AdminTestDb.scalarLong(
            "INSERT INTO punishments (scope, account_id, kind, issued_by) VALUES ('account', ?, 'ban', 'test') RETURNING id",
            id,
        )
        assertNull(service.resolve(token))
    }

    @Test
    fun rankReloadedEachRequest() {
        val id = account()
        val token = service.create(id, null, null)
        AdminTestDb.scalarLong("UPDATE accounts SET rights = 'MOD' WHERE id = ? RETURNING id", id)
        assertEquals(AdminRank.MOD, service.resolve(token)?.rank)
    }

    @Test
    fun storesOnlyHash() {
        val token = service.create(account(), null, null)
        assertEquals(0, AdminTestDb.scalarLong("SELECT count(*) FROM admin_sessions WHERE token_sha256 = ?", token))
        assertEquals(1, AdminTestDb.scalarLong("SELECT count(*) FROM admin_sessions"))
    }

    @Test
    fun deleteAndDeleteForAccount() {
        val id = account()
        val a = service.create(id, null, null)
        val b = service.create(id, null, null)
        service.delete(a)
        assertNull(service.resolve(a))
        assertNotNull(service.resolve(b))
        service.deleteForAccount(id)
        assertNull(service.resolve(b))
    }
}
