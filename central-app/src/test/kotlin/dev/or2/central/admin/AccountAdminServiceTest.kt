package dev.or2.central.admin

import dev.or2.central.auth.CompositePasswordHasher
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AccountAdminServiceTest {
    private val ds = AdminTestDb.dataSource
    private val hasher = CompositePasswordHasher("bcrypt", 4)
    private val sessions = AdminSessionService(ds)
    private val service = AccountAdminService(ds, sessions, AdminAuditRepository(ds), hasher) { emptySet() }

    @BeforeTest fun reset() = AdminTestDb.reset()

    private fun principal(name: String, rights: String): AdminPrincipal {
        val id = AdminTestDb.insertAccount(name, hasher.hash("pass123"), rights)
        return AdminPrincipal(id, name, AdminRank.fromRightsColumn(rights), "x")
    }

    private fun auditCount() = AdminTestDb.scalarLong("SELECT count(*) FROM admin_audit_log")

    private val futureMs get() = System.currentTimeMillis() + 3_600_000

    @Test
    fun modRankChangeDenied() {
        val mod = principal("Helper", "MOD")
        val target = AdminTestDb.insertAccount("Player", "x", "")
        assertEquals(403, assertIs<AdminResult.Fail>(service.changeRank(mod, target, AdminRank.MOD)).status)
        assertEquals("", AdminTestDb.rightsOf(target))
        assertEquals(0, auditCount())
    }

    @Test
    fun adminPromotesPlayerToMod() {
        val admin = principal("Admin", "ADMINISTRATOR")
        val target = AdminTestDb.insertAccount("Player", "x", "")
        assertIs<AdminResult.Ok<*>>(service.changeRank(admin, target, AdminRank.MOD))
        assertEquals("MOD", AdminTestDb.rightsOf(target))
        assertEquals(1, AdminTestDb.scalarLong("SELECT count(*) FROM admin_audit_log WHERE action = 'account.rank' AND target_account_id = ?", target))
    }

    private fun linkToForum(accountId: Long) =
        AdminTestDb.scalarLong("UPDATE accounts SET forum_user_id = 7 WHERE id = ? RETURNING id", accountId)

    @Test
    fun forumAccountRankIsManagedOnTheForum() {
        val owner = principal("Boss", "ADMINISTRATOR,OWNER")
        val target = AdminTestDb.insertAccount("Player", "x", "MOD")
        linkToForum(target)

        for (rank in listOf(AdminRank.PLAYER, AdminRank.MOD, AdminRank.ADMIN)) {
            assertEquals(
                AdminResult.Fail(409, "Rank is managed on the forum."),
                service.changeRank(owner, target, rank),
            )
        }
        assertEquals("MOD", AdminTestDb.rightsOf(target))
        assertEquals(0, auditCount())
        assertTrue(assertIs<AdminResult.Ok<AccountDetail>>(service.detail(owner, target)).value.account.forumManaged)
        val listed = assertIs<AdminResult.Ok<Page<AccountSummary>>>(service.list(owner, null, 1, 25)).value.items
        assertEquals(mapOf("Player" to true, "Boss" to false), listed.associate { it.username to it.forumManaged })
    }

    @Test
    fun ownerCanStillBeGivenAndTakenFromForumAccounts() {
        val owner = principal("Boss", "ADMINISTRATOR,OWNER")
        val target = AdminTestDb.insertAccount("Second", "x", "")
        linkToForum(target)

        assertIs<AdminResult.Ok<*>>(service.changeRank(owner, target, AdminRank.OWNER))
        assertEquals("ADMINISTRATOR,OWNER", AdminTestDb.rightsOf(target))
        assertIs<AdminResult.Ok<*>>(service.changeRank(owner, target, AdminRank.ADMIN))
        assertEquals("ADMINISTRATOR", AdminTestDb.rightsOf(target))
    }

    @Test
    fun lastOwnerCannotDemoteSelf() {
        val owner = principal("Boss", "ADMINISTRATOR,OWNER")
        assertEquals(AdminResult.Fail(409, "At least one owner must remain"), service.changeRank(owner, owner.accountId, AdminRank.ADMIN))
        assertEquals("ADMINISTRATOR,OWNER", AdminTestDb.rightsOf(owner.accountId))
    }

    @Test
    fun ownerMayAppointSecondOwnerThenStepDown() {
        val owner = principal("Boss", "ADMINISTRATOR,OWNER")
        val other = AdminTestDb.insertAccount("Second", "x", "ADMINISTRATOR")
        assertIs<AdminResult.Ok<*>>(service.changeRank(owner, other, AdminRank.OWNER))
        assertIs<AdminResult.Ok<*>>(service.changeRank(owner, owner.accountId, AdminRank.ADMIN))
        assertEquals("ADMINISTRATOR", AdminTestDb.rightsOf(owner.accountId))
    }

    @Test
    fun demoteKillsSessions() {
        val owner = principal("Boss", "ADMINISTRATOR,OWNER")
        val target = AdminTestDb.insertAccount("Helper", "x", "MOD")
        val token = sessions.create(target, null, null)
        service.changeRank(owner, target, AdminRank.PLAYER)
        assertNull(sessions.resolve(token))
    }

    @Test
    fun resetPasswordThenOldFails() {
        val admin = principal("Admin", "ADMINISTRATOR")
        val target = AdminTestDb.insertAccount("Player", hasher.hash("oldpass"), "")
        assertIs<AdminResult.Ok<*>>(service.resetPassword(admin, target, "newpass1"))
        val hash = AdminTestDb.scalarString("SELECT password_hash FROM accounts WHERE id = ?", target)
        assertTrue(hasher.verify(hash, "newpass1"))
        assertEquals(false, hasher.verify(hash, "oldpass"))
        assertEquals(0, AdminTestDb.scalarLong("SELECT count(*) FROM admin_audit_log WHERE details::text LIKE '%newpass1%'"))
    }

    @Test
    fun adminCannotResetAdmin() {
        val admin = principal("Admin", "ADMINISTRATOR")
        val target = AdminTestDb.insertAccount("Other", "x", "ADMINISTRATOR")
        assertEquals(403, assertIs<AdminResult.Fail>(service.resetPassword(admin, target, "newpass1")).status)
    }

    @Test
    fun modBansPlayerAndRowIsActive() {
        val mod = principal("Helper", "MOD")
        val target = AdminTestDb.insertAccount("Player", "x", "")
        val result = service.punish(mod, target, PunishRequest(scope = "account", kind = "ban", reason = "botting"))
        assertIs<AdminResult.Ok<*>>(result)
        assertEquals(1, AdminTestDb.scalarLong("SELECT count(*) FROM punishments WHERE account_id = ? AND status = 'active' AND kind = 'ban' AND issued_by = 'Helper'", target))
    }

    @Test
    fun banKillsTargetAdminSessions() {
        val owner = principal("Boss", "ADMINISTRATOR,OWNER")
        val target = AdminTestDb.insertAccount("Helper", "x", "MOD")
        val token = sessions.create(target, null, null)
        service.punish(owner, target, PunishRequest(scope = "account", kind = "ban", reason = "x"))
        assertNull(sessions.resolve(token))
    }

    @Test
    fun modCannotBanMod() {
        val mod = principal("Helper", "MOD")
        val target = AdminTestDb.insertAccount("Other", "x", "MOD")
        assertEquals(403, assertIs<AdminResult.Fail>(service.punish(mod, target, PunishRequest(scope = "account", kind = "ban", reason = "x"))).status)
        assertEquals(0, AdminTestDb.scalarLong("SELECT count(*) FROM punishments"))
    }

    @Test
    fun tempBanNeedsFutureExpiry() {
        val mod = principal("Helper", "MOD")
        val target = AdminTestDb.insertAccount("Player", "x", "")
        assertEquals(400, assertIs<AdminResult.Fail>(service.punish(mod, target, PunishRequest(scope = "account", kind = "temp_ban", reason = "x"))).status)
        assertEquals(400, assertIs<AdminResult.Fail>(service.punish(mod, target, PunishRequest(scope = "account", kind = "temp_ban", reason = "x", expiresAt = 1000))).status)
        assertIs<AdminResult.Ok<*>>(service.punish(mod, target, PunishRequest(scope = "account", kind = "temp_ban", reason = "x", expiresAt = futureMs)))
    }

    @Test
    fun unknownKindRejected() {
        val mod = principal("Helper", "MOD")
        val target = AdminTestDb.insertAccount("Player", "x", "")
        assertEquals(400, assertIs<AdminResult.Fail>(service.punish(mod, target, PunishRequest(scope = "account", kind = "nuke", reason = "x"))).status)
    }

    @Test
    fun characterOfOtherAccountRejected() {
        val mod = principal("Helper", "MOD")
        val target = AdminTestDb.insertAccount("Player", "x", "")
        val stranger = AdminTestDb.insertAccount("Stranger", "x", "")
        val char = AdminTestDb.insertCharacter(stranger, "Stranger")
        assertEquals(400, assertIs<AdminResult.Fail>(service.punish(mod, target, PunishRequest(scope = "character", characterId = char, kind = "mute", reason = "x"))).status)
    }

    @Test
    fun punishmentStatusRespectsTargetRank() {
        val owner = principal("Boss", "ADMINISTRATOR,OWNER")
        val mod = principal("Helper", "MOD")
        val otherMod = AdminTestDb.insertAccount("Helper Two", "x", "MOD")
        val ok = assertIs<AdminResult.Ok<PunishmentInfo>>(service.punish(owner, otherMod, PunishRequest(scope = "account", kind = "mute", reason = "x")))
        assertEquals(403, assertIs<AdminResult.Fail>(service.setPunishmentStatus(mod, ok.value.id, "inactive")).status)
        assertIs<AdminResult.Ok<*>>(service.setPunishmentStatus(owner, ok.value.id, "inactive"))
        assertEquals(400, assertIs<AdminResult.Fail>(service.setPunishmentStatus(owner, ok.value.id, "bogus")).status)
        assertEquals(404, assertIs<AdminResult.Fail>(service.setPunishmentStatus(owner, 9999, "inactive")).status)
    }

    @Test
    fun displayNameChange() {
        val admin = principal("Admin", "ADMINISTRATOR")
        val target = AdminTestDb.insertAccount("Player", "x", "")
        val char = AdminTestDb.insertCharacter(target, "Oldname")
        val other = AdminTestDb.insertAccount("Taken", "x", "")
        AdminTestDb.insertCharacter(other, "Taken")
        assertIs<AdminResult.Ok<*>>(service.changeDisplayName(admin, target, char, "Newname"))
        assertEquals("Newname", AdminTestDb.scalarString("SELECT display_name FROM account_characters WHERE id = ?", char))
        assertEquals(1, AdminTestDb.scalarLong("SELECT count(*) FROM display_name_holds WHERE held_name = 'Oldname'"))
        assertEquals(409, assertIs<AdminResult.Fail>(service.changeDisplayName(admin, target, char, "Taken")).status)
        assertEquals(400, assertIs<AdminResult.Fail>(service.changeDisplayName(admin, target, char, "")).status)
        assertEquals(404, assertIs<AdminResult.Fail>(service.changeDisplayName(admin, other, char, "Whatever")).status)
    }

    @Test
    fun listSearchAndDetail() {
        val mod = principal("Helper", "MOD")
        val target = AdminTestDb.insertAccount("Zezima", "x", "")
        AdminTestDb.insertCharacter(target, "Zezima")
        AdminTestDb.insertAccount("Other", "x", "")
        val page = assertIs<AdminResult.Ok<Page<AccountSummary>>>(service.list(mod, "zez", 1, 25)).value
        assertEquals(1, page.total)
        assertEquals("Zezima", page.items.single().username)
        assertEquals("PLAYER", page.items.single().rank)
        val all = assertIs<AdminResult.Ok<Page<AccountSummary>>>(service.list(mod, null, 1, 2)).value
        assertEquals(3, all.total)
        assertEquals(2, all.items.size)
        val wildcard = assertIs<AdminResult.Ok<Page<AccountSummary>>>(service.list(mod, "%", 1, 25)).value
        assertEquals(0, wildcard.total)
        val detail = assertIs<AdminResult.Ok<AccountDetail>>(service.detail(mod, target)).value
        assertEquals("Zezima", detail.characters.single().displayName)
        assertNotNull(detail.account)
        assertEquals(404, assertIs<AdminResult.Fail>(service.detail(mod, 9999)).status)
    }

    @Test
    fun detailShowsGameSessionsStoredAsEpochMillis() {
        val mod = principal("Helper", "MOD")
        val target = AdminTestDb.insertAccount("Online", "x", "")
        AdminTestDb.scalarLong("INSERT INTO realms (realm_id, name) VALUES (1, 'main') RETURNING realm_id")
        AdminTestDb.scalarLong("INSERT INTO worlds (world_id, host, activity, realm_id) VALUES (1, 'h', 'a', 1) RETURNING world_id")
        AdminTestDb.scalarLong(
            "INSERT INTO sessions (account_id, world_id, token_hash, created_at, last_seen_at) VALUES (?, 1, '\\x01'::bytea, 1797462130415, 1797462190415) RETURNING id",
            target,
        )
        val detail = assertIs<AdminResult.Ok<AccountDetail>>(service.detail(mod, target)).value
        val session = detail.sessions.single()
        assertEquals(1, session.worldId)
        assertEquals("2026-12-16T23:02:10.415Z", session.createdAt)
        assertEquals("2026-12-16T23:03:10.415Z", session.lastSeenAt)
    }

    @Test
    fun heldDisplayNameOfAnotherCharacterIsRefused() {
        val admin = principal("Admin", "ADMINISTRATOR")
        val target = AdminTestDb.insertAccount("Player", "x", "")
        val char = AdminTestDb.insertCharacter(target, "Player")
        val other = AdminTestDb.insertCharacter(AdminTestDb.insertAccount("Formerly", "x", ""), "Formerly")
        AdminTestDb.scalarLong(
            "INSERT INTO display_name_holds (held_name, release_at, source_character_id) VALUES ('Oldname', now() + interval '10 days', ?) RETURNING 1",
            other,
        )
        assertEquals(409, assertIs<AdminResult.Fail>(service.changeDisplayName(admin, target, char, "oldname")).status)
        assertEquals("Player", AdminTestDb.scalarString("SELECT display_name FROM account_characters WHERE id = ?", char))
    }

    @Test
    fun ownHeldOrExpiredDisplayNameCanBeTaken() {
        val admin = principal("Admin", "ADMINISTRATOR")
        val target = AdminTestDb.insertAccount("Player", "x", "")
        val char = AdminTestDb.insertCharacter(target, "Player")
        AdminTestDb.scalarLong(
            "INSERT INTO display_name_holds (held_name, release_at, source_character_id) VALUES ('Mine', now() + interval '10 days', ?) RETURNING 1",
            char,
        )
        AdminTestDb.scalarLong("INSERT INTO display_name_holds (held_name, release_at) VALUES ('Expired', now() - interval '1 day') RETURNING 1")
        assertIs<AdminResult.Ok<*>>(service.changeDisplayName(admin, target, char, "Expired"))
        assertIs<AdminResult.Ok<*>>(service.changeDisplayName(admin, target, char, "Mine"))
    }

    @Test
    fun detailShowsPlaneFromProgress() {
        val mod = principal("Helper", "MOD")
        val target = AdminTestDb.insertAccount("Climber", "x", "")
        val char = AdminTestDb.insertCharacter(target, "Climber")
        AdminTestDb.scalarLong("INSERT INTO main.character_progress (character_id, level) VALUES (?, 2) RETURNING 1", char)
        val detail = assertIs<AdminResult.Ok<AccountDetail>>(service.detail(mod, target)).value
        assertEquals(2, detail.characters.single().plane)
    }

    @Test
    fun punishmentNeedsAReason() {
        val mod = principal("Helper", "MOD")
        val target = AdminTestDb.insertAccount("Player", "x", "")
        assertEquals(400, assertIs<AdminResult.Fail>(service.punish(mod, target, PunishRequest(scope = "account", kind = "ban", reason = "  "))).status)
        assertEquals(0, AdminTestDb.scalarLong("SELECT count(*) FROM punishments"))
    }
}
