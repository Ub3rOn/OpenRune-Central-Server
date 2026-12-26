package dev.or2.central.registration

import dev.or2.central.admin.AccountAdminService
import dev.or2.central.admin.AdminAuthService
import dev.or2.central.admin.AdminPrincipal
import dev.or2.central.admin.AdminRank
import dev.or2.central.admin.AdminResult
import dev.or2.central.admin.AdminSessionService
import dev.or2.central.admin.AdminTestDb
import dev.or2.central.admin.AuthResult
import dev.or2.central.admin.LoginThrottle
import dev.or2.central.admin.SetupCode
import dev.or2.central.auth.CompositePasswordHasher
import dev.or2.central.registration.RegistrationTestSupport.failure
import dev.or2.central.registration.RegistrationTestSupport.hashOf
import dev.or2.central.registration.RegistrationTestSupport.login
import dev.or2.central.worldlink.protocol.WorldOpcodes
import java.sql.Timestamp
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RegistrationServiceTest {
    private val service = RegistrationTestSupport.service()

    @BeforeTest fun reset() = AdminTestDb.reset()

    private fun accountCount() = AdminTestDb.scalarLong("SELECT count(*) FROM accounts")

    private fun create(name: String = "Jeroen G", hash: String = ARGON2ID_HASH) = service.create(name, hash, "a@example.test")

    private fun failureOf(block: () -> Unit) = assertFailsWith<RegistrationFailure> { block() }

    @Test
    fun migrationRunsTwice() {
        val sql = javaClass.classLoader.getResourceAsStream("db/migration/V36__forum_registration.sql")!!.reader().readText()
        AdminTestDb.dataSource.connection.use { conn ->
            conn.createStatement().use {
                it.execute(sql)
                it.execute(sql)
            }
        }
    }

    @Test
    fun checkNameAnswersEveryCode() {
        AdminTestDb.insertAccount("Jeroen 1", "x", "")
        val expected =
            mapOf(
                "!!!" to "empty",
                "abcdefghijklm" to "too_long",
                "x".repeat(65) to "too_long",
                "Mod Jeroen" to "contains_mod",
                "Jagex" to "deceptive",
                "badword" to "profanity",
                "Jérôme" to "illegal_characters",
                "jeroen1" to "taken",
                "jeroen_g!" to "cleaned",
                "jeroen  g" to "cleaned",
            )
        for ((name, code) in expected) {
            val check = service.checkName(name)
            assertEquals(false, check.ok, name)
            assertEquals(code, check.code, name)
            assertTrue(!check.message.isNullOrBlank(), name)
        }
        assertEquals("Jeroeng", service.checkName("jeroen_g!").displayName)
        assertEquals("Jeroen G", service.checkName("jeroen  g").displayName)
        assertEquals(NameCheck(ok = true, canonical = "jeroen g", displayName = "Jeroen G"), service.checkName("jeroen g"))
    }

    @Test
    fun characterDisplayNamesCountAsTaken() {
        AdminTestDb.insertCharacter(AdminTestDb.insertAccount("Other", "x", ""), "Jeroen G")
        assertEquals("taken", service.checkName("jeroeng").code)
        assertEquals("name_taken", failureOf { create("jeroeng") }.code)
    }

    @Test
    fun pendingAccountCanOnlyLogInAfterActivation() {
        RegistrationTestSupport.createRealmAndWorld(requireRegistration = true)
        val created = create("jeroen g")
        assertEquals("Jeroen G", created.displayName)

        val pending = failure("jeroen g", PASSWORD)
        assertEquals(WorldOpcodes.LOGIN_FAIL_WORLD_ACCESS, pending.code)
        assertEquals("Your account is not activated yet.", pending.scriptLines?.first)
        assertEquals(WorldOpcodes.LOGIN_FAIL_INVALID, failure("jeroen g", "wrong").code)

        service.link(created.accountId, 42)
        service.link(created.accountId, 42)
        service.activate(42)
        service.activate(42)
        assertEquals(created.accountId, login("Jeroen G", PASSWORD).getOrThrow().accountId)
    }

    @Test
    fun linkRefusesSecondLinksAndOldAccounts() {
        val old = AdminTestDb.insertAccount("claudetest", "x", "")
        val first = create().accountId
        val second = create("Second").accountId
        assertEquals(409, failureOf { service.link(old, 1) }.status)
        service.link(first, 1)
        assertEquals(409, failureOf { service.link(first, 2) }.status)
        assertEquals(409, failureOf { service.link(second, 1) }.status)
        assertEquals(404, failureOf { service.link(999_999, 3) }.status)
        assertEquals("not_found", failureOf { service.activate(999) }.code)
        assertEquals("not_found", failureOf { service.setEmail(999, "a@example.test") }.code)
    }

    @Test
    fun passwordChangeReplacesTheOldPassword() {
        RegistrationTestSupport.createRealmAndWorld(requireRegistration = true)
        val id = create().accountId
        service.link(id, 7)
        service.activate(7)
        service.setPassword(7, OTHER_HASH)
        service.setPassword(7, OTHER_HASH)
        assertEquals(WorldOpcodes.LOGIN_FAIL_INVALID, failure("Jeroen G", PASSWORD).code)
        assertTrue(login("Jeroen G", OTHER_PASSWORD).isSuccess)
        assertEquals(1, AdminTestDb.scalarLong("SELECT count(*) FROM admin_audit_log WHERE action = 'registration.password'"))
    }

    @Test
    fun bcryptAccountCanLogIn() {
        RegistrationTestSupport.createRealmAndWorld(requireRegistration = true)
        service.link(create(hash = BCRYPT_HASH).accountId, 7)
        service.activate(7)
        assertTrue(login("Jeroen G", PASSWORD).isSuccess)
    }

    @Test
    fun weakOrForeignHashesAreRefused() {
        for (hash in listOf("\$argon2i\$v=19\$m=65536,t=4,p=1\$c2FsdHNhbHQ\$aGFzaGhhc2hoYXNoaGFzaGhhc2g", "\$H\$9IQRaTwmfeRo7ud9Fh4E2PdI0S3r.L0", ARGON2ID_HASH.replace("t=4", "t=1"), ARGON2ID_HASH.replace("m=65536", "m=999999"))) {
            assertEquals("invalid_hash", failureOf { create(hash = hash) }.code, hash)
        }
        assertEquals(0, accountCount())
    }

    @Test
    fun emailIsStoredAndValidated() {
        val id = create().accountId
        service.link(id, 7)
        service.setEmail(7, "new@example.test")
        assertEquals("new@example.test", AdminTestDb.scalarString("SELECT email FROM accounts WHERE id = ?", id))
        for (bad in listOf("", "no-at", "a@b@c", "@b", "a@", "a b@c", "a".repeat(250) + "@b.nl")) {
            assertEquals("invalid_email", failureOf { service.setEmail(7, bad) }.code, bad)
        }
        assertEquals("new@example.test", AdminTestDb.scalarString("SELECT email FROM accounts WHERE id = ?", id))
    }

    @Test
    fun devRealmAndAdminLoginKeepTheForumHash() {
        RegistrationTestSupport.createRealmAndWorld(requireRegistration = true, devMode = true)
        val id = create().accountId
        service.link(id, 7)
        service.activate(7)
        assertTrue(login("Jeroen G", PASSWORD).isSuccess)

        AdminTestDb.scalarLong("UPDATE accounts SET rights = 'MOD' WHERE id = ? RETURNING id", id)
        val hasher = CompositePasswordHasher("bcrypt", 4)
        val auth =
            AdminAuthService(AdminTestDb.dataSource, hasher, AdminSessionService(AdminTestDb.dataSource), LoginThrottle(), RegistrationTestSupport.audit, SetupCode("A")) { emptySet() }
        assertIs<AuthResult.Ok>(auth.login("Jeroen G", PASSWORD, "1.2.3.4", null))
        Thread.sleep(500)
        assertEquals(ARGON2ID_HASH, hashOf(id))
    }

    @Test
    fun requiredRegistrationStopsUnknownNames() {
        RegistrationTestSupport.createRealmAndWorld(requireRegistration = true)
        val refused = failure("Nobody", PASSWORD)
        assertEquals(WorldOpcodes.LOGIN_FAIL_WORLD_ACCESS, refused.code)
        assertEquals(Triple("No account exists with that name.", "Create one on the forum first:", FORUM_URL), refused.scriptLines)
        assertEquals(0, accountCount())
    }

    @Test
    fun withoutRequiredRegistrationUnknownNamesAreCreated() {
        RegistrationTestSupport.createRealmAndWorld(requireRegistration = false)
        assertTrue(login("Nobody", PASSWORD).isSuccess)
        assertEquals(1, accountCount())
    }

    @Test
    fun accountsFromBeforeRegistrationStillLogIn() {
        RegistrationTestSupport.createRealmAndWorld(requireRegistration = true)
        AdminTestDb.insertAccount("claudetest", CompositePasswordHasher("bcrypt", 4).hash(PASSWORD), "")
        assertTrue(login("claudetest", PASSWORD).isSuccess)
    }

    @Test
    fun panelCannotRenameForumAccounts() {
        val id = create().accountId
        service.link(id, 7)
        val character = AdminTestDb.insertCharacter(id, "Jeroen G")
        val admin = AdminTestDb.insertAccount("Admin", "x", "ADMINISTRATOR")
        val admins =
            AccountAdminService(AdminTestDb.dataSource, AdminSessionService(AdminTestDb.dataSource), RegistrationTestSupport.audit, CompositePasswordHasher("bcrypt", 4)) { emptySet() }
        val result = admins.changeDisplayName(AdminPrincipal(admin, "Admin", AdminRank.ADMIN, "x"), id, character, "Renamed")
        assertEquals(AdminResult.Fail(409, "Display name follows the forum name."), result)
    }

    @Test
    fun simultaneousRegistrationsMakeOneAccount() {
        val pool = Executors.newFixedThreadPool(2)
        try {
            repeat(5) { round ->
                val start = CountDownLatch(1)
                val results =
                    listOf("Twin $round", "twin$round").map { name ->
                        pool.submit<Int> {
                            start.await()
                            try {
                                create(name)
                                201
                            } catch (f: RegistrationFailure) {
                                f.status
                            }
                        }
                    }
                start.countDown()
                assertEquals(listOf(201, 409), results.map { it.get() }.sorted())
            }
        } finally {
            pool.shutdown()
        }
        assertEquals(5, accountCount())
    }

    @Test
    fun rollbackOnlyRemovesUnlinkedPendingAccounts() {
        val old = AdminTestDb.insertAccount("claudetest", "x", "")
        val linked = create().accountId
        service.link(linked, 7)
        val loose = create("Loose").accountId
        assertEquals(409, failureOf { service.rollback(old) }.status)
        assertEquals(409, failureOf { service.rollback(linked) }.status)
        service.rollback(loose)
        service.rollback(loose)
        assertEquals(2, accountCount())
    }

    @Test
    fun cleanupRemovesOnlyStaleUnlinkedRegistrations() {
        val hour = 3_600_000L
        val now = System.currentTimeMillis()
        fun age(id: Long, hours: Int) =
            AdminTestDb.dataSource.connection.use { conn ->
                conn.prepareStatement("UPDATE accounts SET created_at = ? WHERE id = ?").use {
                    it.setTimestamp(1, Timestamp(now - hours * hour))
                    it.setLong(2, id)
                    it.executeUpdate()
                }
            }
        val stale = create("Stale").accountId
        val fresh = create("Fresh").accountId
        val linked = create("Linked").accountId
        val old = AdminTestDb.insertAccount("claudetest", "x", "")
        service.link(linked, 7)
        for (id in listOf(stale, linked, old)) age(id, 25)
        age(fresh, 23)

        assertEquals(1, RegistrationTestSupport.service { now }.deleteOrphans())

        assertEquals(3, accountCount())
        assertEquals(0, AdminTestDb.scalarLong("SELECT count(*) FROM accounts WHERE id = ?", stale))
        assertEquals(1, AdminTestDb.scalarLong("SELECT count(*) FROM admin_audit_log WHERE action = 'registration.cleanup'"))
        assertNull(RegistrationTestSupport.audit.page(1, 50).items.first { it.action == "registration.cleanup" }.targetAccountId)
        assertTrue(service.checkName("Stale").ok)
    }
}
