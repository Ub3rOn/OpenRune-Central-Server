package dev.or2.central.admin

import dev.or2.central.account.Rights
import kotlin.test.Test
import kotlin.test.assertEquals

class AdminRankTest {
    @Test fun parsesOwner() = assertEquals(AdminRank.OWNER, AdminRank.fromRightsColumn("ADMINISTRATOR,OWNER"))

    @Test fun parsesDevAdmin() = assertEquals(AdminRank.ADMIN, AdminRank.fromRightsColumn("ADMINISTRATOR,DEV"))

    @Test fun parsesMod() = assertEquals(AdminRank.MOD, AdminRank.fromRightsColumn("MOD"))

    @Test
    fun parsesEmptyAndNull() {
        assertEquals(AdminRank.PLAYER, AdminRank.fromRightsColumn(""))
        assertEquals(AdminRank.PLAYER, AdminRank.fromRightsColumn(null))
    }

    @Test fun parsesLowercaseWithSpaces() = assertEquals(AdminRank.OWNER, AdminRank.fromRightsColumn(" administrator , owner "))

    @Test fun buildOwner() = assertEquals("ADMINISTRATOR,OWNER", rightsColumnFor(AdminRank.OWNER, ""))

    @Test fun buildKeepsDev() = assertEquals("MOD,DEV", rightsColumnFor(AdminRank.MOD, "ADMINISTRATOR,DEV"))

    @Test fun buildAdminDropsOwner() = assertEquals("ADMINISTRATOR,DEV", rightsColumnFor(AdminRank.ADMIN, "ADMINISTRATOR,OWNER,DEV"))

    @Test fun playerClearsAll() = assertEquals("", rightsColumnFor(AdminRank.PLAYER, "ADMINISTRATOR,DEV"))

    @Test
    fun gameStillSeesAdministratorForOwner() =
        assertEquals(Rights.ADMINISTRATOR, Rights.fromRightsColumn(rightsColumnFor(AdminRank.OWNER, "")))
}
