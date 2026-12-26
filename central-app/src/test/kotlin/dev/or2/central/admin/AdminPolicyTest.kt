package dev.or2.central.admin

import dev.or2.central.admin.AdminAction.ChangeDisplayName
import dev.or2.central.admin.AdminAction.ChangeRank
import dev.or2.central.admin.AdminAction.EditWorlds
import dev.or2.central.admin.AdminAction.Punish
import dev.or2.central.admin.AdminAction.ResetPassword
import dev.or2.central.admin.AdminAction.ViewAccounts
import dev.or2.central.admin.AdminAction.ViewAudit
import dev.or2.central.admin.AdminAction.ViewWorlds
import dev.or2.central.admin.AdminRank.ADMIN
import dev.or2.central.admin.AdminRank.MOD
import dev.or2.central.admin.AdminRank.OWNER
import dev.or2.central.admin.AdminRank.PLAYER
import dev.or2.central.admin.PolicyResult.Allowed
import dev.or2.central.admin.PolicyResult.Denied
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class AdminPolicyTest {
    @Test fun onlyOwnerEditsSaves() {
        assertEquals(Allowed, AdminPolicy.check(OWNER, AdminAction.EditSave))
        assertIs<Denied>(AdminPolicy.check(ADMIN, AdminAction.EditSave))
        assertIs<Denied>(AdminPolicy.check(MOD, AdminAction.EditSave))
    }

    @Test fun modViewsContentButCannotEditIt() {
        assertEquals(Allowed, AdminPolicy.check(MOD, AdminAction.ViewContent))
        assertIs<Denied>(AdminPolicy.check(MOD, AdminAction.EditContent))
        assertIs<Denied>(AdminPolicy.check(PLAYER, AdminAction.ViewContent))
        assertEquals(Allowed, AdminPolicy.check(ADMIN, AdminAction.EditContent))
        assertEquals(Allowed, AdminPolicy.check(OWNER, AdminAction.EditContent))
    }

    @Test fun onlyOwnerKicks() {
        assertEquals(Allowed, AdminPolicy.check(OWNER, AdminAction.KickPlayer))
        assertIs<Denied>(AdminPolicy.check(ADMIN, AdminAction.KickPlayer))
    }

    @Test fun modCannotChangeRank() = assertIs<Denied>(AdminPolicy.check(MOD, ChangeRank(MOD), PLAYER))

    @Test fun modCanBanPlayer() = assertEquals(Allowed, AdminPolicy.check(MOD, Punish, PLAYER))

    @Test fun modCannotBanMod() = assertIs<Denied>(AdminPolicy.check(MOD, Punish, MOD))

    @Test fun adminCanPromoteToMod() = assertEquals(Allowed, AdminPolicy.check(ADMIN, ChangeRank(MOD), PLAYER))

    @Test fun adminCanDemoteModToPlayer() = assertEquals(Allowed, AdminPolicy.check(ADMIN, ChangeRank(PLAYER), MOD))

    @Test fun adminCannotPromoteToAdmin() = assertIs<Denied>(AdminPolicy.check(ADMIN, ChangeRank(ADMIN), PLAYER))

    @Test fun adminCannotTouchOtherAdmin() = assertIs<Denied>(AdminPolicy.check(ADMIN, ChangeRank(MOD), ADMIN))

    @Test fun adminCannotResetOtherAdmin() = assertIs<Denied>(AdminPolicy.check(ADMIN, ResetPassword, ADMIN))

    @Test fun modCannotResetPassword() = assertIs<Denied>(AdminPolicy.check(MOD, ResetPassword, PLAYER))

    @Test fun ownerCanPromoteToOwner() = assertEquals(Allowed, AdminPolicy.check(OWNER, ChangeRank(OWNER), ADMIN))

    @Test
    fun lastOwnerStays() =
        assertEquals(
            Denied(409, "At least one owner must remain"),
            AdminPolicy.check(OWNER, ChangeRank(ADMIN), OWNER, ownerCount = 1),
        )

    @Test fun secondOwnerMayBeDemoted() = assertEquals(Allowed, AdminPolicy.check(OWNER, ChangeRank(ADMIN), OWNER, ownerCount = 2))

    @Test fun ownerKeepingOwnerRankIsFine() = assertEquals(Allowed, AdminPolicy.check(OWNER, ChangeRank(OWNER), OWNER, ownerCount = 1))

    @Test fun nobodyPunishesOwner() = assertIs<Denied>(AdminPolicy.check(OWNER, Punish, OWNER))

    @Test fun modCannotEditWorlds() = assertIs<Denied>(AdminPolicy.check(MOD, EditWorlds))

    @Test fun modCannotSeeAudit() = assertIs<Denied>(AdminPolicy.check(MOD, ViewAudit))

    @Test fun modCannotChangeDisplayName() = assertIs<Denied>(AdminPolicy.check(MOD, ChangeDisplayName, PLAYER))

    @Test
    fun playerCanDoNothing() {
        for (action in listOf(ViewAccounts, ViewWorlds, Punish, ViewAudit, EditWorlds)) {
            assertIs<Denied>(AdminPolicy.check(PLAYER, action, PLAYER), "$action")
        }
    }

    @Test
    fun modViews() {
        assertEquals(Allowed, AdminPolicy.check(MOD, ViewAccounts))
        assertEquals(Allowed, AdminPolicy.check(MOD, ViewWorlds))
    }

    @Test
    fun adminEdits() {
        assertEquals(Allowed, AdminPolicy.check(ADMIN, EditWorlds))
        assertEquals(Allowed, AdminPolicy.check(ADMIN, ViewAudit))
        assertEquals(Allowed, AdminPolicy.check(ADMIN, ChangeDisplayName, MOD))
        assertEquals(Allowed, AdminPolicy.check(ADMIN, ResetPassword, MOD))
    }

    @Test
    fun targetMustBeStrictlyLowerForEveryRankAction() {
        val actions = listOf(Punish, ChangeDisplayName, ResetPassword, ChangeRank(PLAYER))
        for (actor in listOf(MOD, ADMIN)) {
            for (action in actions) {
                assertIs<Denied>(AdminPolicy.check(actor, action, actor), "$actor $action on equal")
                assertIs<Denied>(AdminPolicy.check(actor, action, OWNER), "$actor $action on owner")
            }
        }
    }
}
