package dev.or2.central.admin

import dev.or2.central.auth.CompositePasswordHasher
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class AdminAuthServiceTest {
    private val hasher = CompositePasswordHasher("bcrypt", 4)
    private val sessions = AdminSessionService(AdminTestDb.dataSource)
    private val code = SetupCode("ABCD-EFGH")
    private val service =
        AdminAuthService(
            dataSource = AdminTestDb.dataSource,
            hasher = hasher,
            sessions = sessions,
            throttle = LoginThrottle(),
            audit = AdminAuditRepository(AdminTestDb.dataSource),
            setupCode = code,
            badWordRoots = { emptySet() },
        )

    @BeforeTest fun reset() = AdminTestDb.reset()

    private val invalid = AuthResult.Fail(401, "Wrong name or password")

    @Test
    fun setupCreatesNewOwner() {
        assertTrue(service.needsOwner())
        val result = assertIs<AuthResult.Ok>(service.setup("ABCD-EFGH", "Boss", "secret12", "ip", "ua"))
        assertEquals(AdminRank.OWNER, result.principal.rank)
        assertEquals("ADMINISTRATOR,OWNER", AdminTestDb.rightsOf(result.principal.accountId))
        assertEquals(AdminRank.OWNER, sessions.resolve(result.rawToken)?.rank)
        assertFalse(service.needsOwner())
        assertEquals(1, AdminTestDb.scalarLong("SELECT count(*) FROM admin_audit_log WHERE action = 'setup.owner'"))
    }

    @Test
    fun setupCodeIgnoresCaseAndDash() =
        assertIs<AuthResult.Ok>(service.setup("abcdefgh", "Boss", "secret12", null, null)).let { }

    @Test
    fun setupPromotesExistingAccountWithRightPassword() {
        val id = AdminTestDb.insertAccount("Jeroen", hasher.hash("mypass1"), "ADMINISTRATOR,DEV")
        val result = assertIs<AuthResult.Ok>(service.setup("ABCD-EFGH", "jeroen", "mypass1", null, null))
        assertEquals(id, result.principal.accountId)
        assertEquals("ADMINISTRATOR,OWNER,DEV", AdminTestDb.rightsOf(id))
    }

    @Test
    fun setupRejectsExistingAccountWithWrongPassword() {
        val id = AdminTestDb.insertAccount("Jeroen", hasher.hash("mypass1"), "")
        assertEquals(invalid, service.setup("ABCD-EFGH", "Jeroen", "wrong", null, null))
        assertEquals("", AdminTestDb.rightsOf(id))
        assertTrue(service.needsOwner())
    }

    @Test
    fun setupRejectsWrongCode() {
        assertEquals(AuthResult.Fail(403, "Wrong setup code"), service.setup("XXXX-XXXX", "Boss", "secret12", null, null))
        assertEquals(0, AdminTestDb.scalarLong("SELECT count(*) FROM accounts"))
    }

    @Test
    fun setupRejectsShortPassword() {
        assertIs<AuthResult.Fail>(service.setup("ABCD-EFGH", "Boss", "abc", null, null))
        assertEquals(0, AdminTestDb.scalarLong("SELECT count(*) FROM accounts"))
    }

    @Test
    fun setupAfterOwnerIs409() {
        service.setup("ABCD-EFGH", "Boss", "secret12", null, null)
        assertEquals(AuthResult.Fail(409, "There is already an owner"), service.setup("ABCD-EFGH", "Other", "secret12", null, null))
    }

    @Test
    fun concurrentSetupMakesOneOwner() {
        val pool = Executors.newFixedThreadPool(2)
        val start = CountDownLatch(1)
        val futures =
            listOf("First", "Second").map { name ->
                pool.submit<AuthResult> {
                    start.await()
                    service.setup("ABCD-EFGH", name, "secret12", null, null)
                }
            }
        start.countDown()
        val results = futures.map { it.get(30, TimeUnit.SECONDS) }
        pool.shutdown()
        assertEquals(1, results.count { it is AuthResult.Ok })
        assertEquals(1, results.count { it == AuthResult.Fail(409, "There is already an owner") })
        assertEquals(1, AdminTestDb.scalarLong("SELECT count(*) FROM accounts WHERE rights LIKE '%OWNER%'"))
    }

    @Test
    fun loginOkForMod() {
        AdminTestDb.insertAccount("Helper", hasher.hash("modpass1"), "MOD")
        val ok = assertIs<AuthResult.Ok>(service.login("helper", "modpass1", "ip", null))
        assertEquals(AdminRank.MOD, ok.principal.rank)
    }

    @Test
    fun loginSameErrorForPlayerUnknownAndWrongPassword() {
        AdminTestDb.insertAccount("Player", hasher.hash("pass123"), "")
        AdminTestDb.insertAccount("Helper", hasher.hash("modpass1"), "MOD")
        assertEquals(invalid, service.login("Player", "pass123", "ip1", null))
        assertEquals(invalid, service.login("Nobody", "pass123", "ip2", null))
        assertEquals(invalid, service.login("Helper", "wrong", "ip3", null))
    }

    @Test
    fun loginBlockedWhenBanned() {
        val id = AdminTestDb.insertAccount("Helper", hasher.hash("modpass1"), "MOD")
        AdminTestDb.scalarLong(
            "INSERT INTO punishments (scope, account_id, kind, issued_by) VALUES ('account', ?, 'ban', 'test') RETURNING id",
            id,
        )
        assertEquals(AuthResult.Fail(403, "This account is blocked"), service.login("Helper", "modpass1", "ip", null))
    }

    @Test
    fun loginThrottledAfterFiveFailures() {
        AdminTestDb.insertAccount("Helper", hasher.hash("modpass1"), "MOD")
        repeat(5) { service.login("Helper", "wrong", "ip$it", null) }
        assertEquals(
            AuthResult.Fail(429, "Too many attempts, try again in a minute"),
            service.login("Helper", "modpass1", "ipX", null),
        )
    }

    @Test
    fun setupIsThrottledAfterWrongCodes() {
        repeat(5) { assertEquals(403, assertIs<AuthResult.Fail>(service.setup("WRONG-CODE", "Boss", "secret12", "ip$it", null)).status) }
        assertEquals(429, assertIs<AuthResult.Fail>(service.setup("ABCD-EFGH", "Boss", "secret12", "ipZ", null)).status)
        assertTrue(service.needsOwner())
    }

    @Test
    fun setupRefusesBlockedAccount() {
        val id = AdminTestDb.insertAccount("Jeroen", hasher.hash("mypass1"), "")
        AdminTestDb.scalarLong(
            "INSERT INTO punishments (account_id, scope, kind, reason, issued_by, status) VALUES (?, 'account', 'ban', 'x', 'x', 'active') RETURNING id",
            id,
        )
        assertEquals(403, assertIs<AuthResult.Fail>(service.setup("ABCD-EFGH", "Jeroen", "mypass1", null, null)).status)
        assertEquals("", AdminTestDb.rightsOf(id))
    }

    @Test
    fun loginForUnknownNameStillChecksAPassword() {
        var verifies = 0
        val counting =
            object : dev.or2.central.auth.PasswordHasher by hasher {
                override fun verify(storedHash: String, plainPassword: String): Boolean {
                    verifies++
                    return hasher.verify(storedHash, plainPassword)
                }
            }
        val timed =
            AdminAuthService(AdminTestDb.dataSource, counting, sessions, LoginThrottle(), AdminAuditRepository(AdminTestDb.dataSource), code) { emptySet() }
        assertEquals(invalid, timed.login("Nobody", "whatever1", "ip", null))
        assertEquals(1, verifies)
    }
}
