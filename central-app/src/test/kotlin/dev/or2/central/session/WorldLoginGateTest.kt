package dev.or2.central.session

import dev.or2.central.admin.AdminAuditRepository
import dev.or2.central.admin.AdminPrincipal
import dev.or2.central.admin.AdminRank
import dev.or2.central.admin.AdminResult
import dev.or2.central.admin.AdminTestDb
import dev.or2.central.admin.WorldAdminService
import dev.or2.central.admin.WorldInput
import dev.or2.central.auth.CompositePasswordHasher
import dev.or2.central.registration.PASSWORD
import dev.or2.central.registration.RegistrationTestSupport
import dev.or2.central.worldlink.protocol.WorldOpcodes
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class WorldLoginGateTest {
    private val ds = AdminTestDb.dataSource
    private val worlds = WorldAdminService(ds, AdminAuditRepository(ds))
    private val hash = CompositePasswordHasher("bcrypt", 4).hash(PASSWORD)
    private val world = WorldInput(worldId = 1, host = "h", activity = "a", realmId = 255)

    @BeforeTest
    fun reset() {
        AdminTestDb.reset()
        RegistrationTestSupport.createRealmAndWorld(requireRegistration = true)
        AdminTestDb.insertAccount("Big Bob", hash, "")
        AdminTestDb.insertAccount("Stranger", hash, "")
        AdminTestDb.insertAccount("Helper", hash, "MOD")
    }

    private fun save(input: WorldInput) {
        val owner = AdminPrincipal(AdminTestDb.insertAccount("Boss", hash, "OWNER"), "Boss", AdminRank.OWNER, "x")
        assertIs<AdminResult.Ok<*>>(worlds.update(owner, 1, input))
    }

    private fun mayLogin(name: String): Boolean = RegistrationTestSupport.login(name, PASSWORD).isSuccess

    @Test
    fun whitelistLetsOnlyListedAccountsIn() {
        save(world.copy(loginGateWhitelistEnabled = true, whitelist = listOf("big bob")))

        assertTrue(mayLogin("Big Bob"))
        assertEquals(WorldOpcodes.LOGIN_FAIL_WORLD_WHITELIST, RegistrationTestSupport.failure("Stranger", PASSWORD).code)
    }

    @Test
    fun emptyWhitelistRestrictsNobody() {
        save(world.copy(loginGateWhitelistEnabled = true))

        assertTrue(mayLogin("Stranger"))
    }

    @Test
    fun rankGateWorksWithoutWhitelist() {
        save(world.copy(loginGateRightsEnabled = true, loginMinRightsToken = "MOD"))

        assertTrue(mayLogin("Helper"))
        assertIs<LoginException>(RegistrationTestSupport.login("Stranger", PASSWORD).exceptionOrNull())
    }

    @Test
    fun whitelistOrRankIsEnough() {
        save(
            world.copy(
                loginGateRightsEnabled = true,
                loginMinRightsToken = "MOD",
                loginGateWhitelistEnabled = true,
                whitelist = listOf("Big Bob"),
            ),
        )

        assertTrue(mayLogin("Big Bob"))
        assertTrue(mayLogin("Helper"))
        assertIs<LoginException>(RegistrationTestSupport.login("Stranger", PASSWORD).exceptionOrNull())
    }
}
