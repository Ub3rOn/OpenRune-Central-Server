package dev.or2.central.admin

import dev.or2.central.auth.PasswordHasher
import dev.or2.central.display.DisplayNameStaffResult
import dev.or2.central.display.DisplayNamePolicy
import java.sql.Connection
import java.sql.ResultSet
import java.sql.Timestamp
import javax.sql.DataSource
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.sql.SQLException

class AccountAdminService(
    private val dataSource: DataSource,
    private val sessions: AdminSessionService,
    private val audit: AdminAuditRepository,
    private val hasher: PasswordHasher,
    private val badWordRoots: () -> Set<String>,
) {
    fun list(actor: AdminPrincipal, query: String?, page: Int, pageSize: Int): AdminResult<Page<AccountSummary>> {
        AdminPolicy.check(actor.rank, AdminAction.ViewAccounts).failOn()?.let { return it }
        val pattern = query?.trim()?.takeIf { it.isNotEmpty() }?.let { "%" + escapeLike(it) + "%" }
        return dataSource.connection.use { conn ->
            val total = conn.queryOne("accounts_count", pattern, pattern) { it.getLong(1) } ?: 0L
            val items = conn.queryList("accounts_page", pattern, pattern, pageSize, (page - 1) * pageSize, map = ::summary)
            AdminResult.Ok(Page(items, total, page, pageSize))
        }
    }

    fun detail(actor: AdminPrincipal, accountId: Long): AdminResult<AccountDetail> {
        AdminPolicy.check(actor.rank, AdminAction.ViewAccounts).failOn()?.let { return it }
        return dataSource.connection.use { conn ->
            val account = conn.queryOne("account_summary", accountId, map = ::summary) ?: return@use NOT_FOUND
            AdminResult.Ok(
                AccountDetail(
                    account = account,
                    characters =
                        conn.queryList("account_characters", accountId) { rs ->
                            CharacterInfo(
                                id = rs.getLong("id"),
                                displayName = rs.getString("display_name"),
                                plane = rs.getInt("plane"),
                                worldId = rs.longOrNull("world_id")?.toInt(),
                                lastLogin = rs.isoOrNull("last_login"),
                                onlineWorldId = rs.longOrNull("online_central_world_id")?.toInt(),
                            )
                        },
                    sessions =
                        conn.queryList("account_sessions", accountId) { rs ->
                            SessionInfo(rs.getLong("id"), rs.longOrNull("world_id")?.toInt(), rs.isoOrNull("created_at"), rs.isoOrNull("last_seen_at"))
                        },
                    punishments = conn.queryList("punishments_for_account", accountId, accountId, map = ::punishment),
                ),
            )
        }
    }

    fun changeRank(actor: AdminPrincipal, accountId: Long, to: AdminRank): AdminResult<AccountSummary> =
        dataSource.inAdminTransaction { conn ->
            val target = lockAccount(conn, accountId)
            val from = AdminRank.fromRightsColumn(target.rights)
            requireAllowed(AdminPolicy.check(actor.rank, AdminAction.ChangeRank(to), from, ownerCountLocked(conn)))
            if (target.forumUserId != null && from != AdminRank.OWNER && to != AdminRank.OWNER) {
                fail(409, "Rank is managed on the forum.")
            }
            updateRights(conn, accountId, rightsColumnFor(to, target.rights))
            if (to == AdminRank.PLAYER) sessions.deleteForAccount(accountId, conn)
            audit(conn, actor, "account.rank", accountId) {
                put("from", JsonPrimitive(from.name))
                put("to", JsonPrimitive(to.name))
            }
            conn.queryOne("account_summary", accountId, map = ::summary)!!
        }

    fun resetPassword(actor: AdminPrincipal, accountId: Long, newPassword: String): AdminResult<OkResult> {
        AdminAuthService.validatePassword(newPassword)?.let { return AdminResult.Fail(it.status, it.message) }
        return dataSource.inAdminTransaction { conn ->
            val target = lockAccount(conn, accountId)
            requireAllowed(AdminPolicy.check(actor.rank, AdminAction.ResetPassword, AdminRank.fromRightsColumn(target.rights)))
            conn.update("account_update_password", hasher.hash(newPassword), accountId)
            sessions.deleteForAccount(accountId, conn)
            audit(conn, actor, "account.password", accountId) {}
            OkResult()
        }
    }

    fun changeDisplayName(actor: AdminPrincipal, accountId: Long, characterId: Long, displayName: String): AdminResult<CharacterInfo> =
        dataSource.inAdminTransaction { conn ->
            val target = lockAccount(conn, accountId)
            requireAllowed(AdminPolicy.check(actor.rank, AdminAction.ChangeDisplayName, AdminRank.fromRightsColumn(target.rights)))
            if (target.forumUserId != null) fail(409, "Display name follows the forum name.")
            if (conn.queryOne("character_belongs_to_account", characterId, accountId) { true } == null) fail(404, "Character not found")
            val sanitized =
                when (val r = DisplayNamePolicy.validateStaffPanelFormat(displayName, badWordRoots())) {
                    is DisplayNameStaffResult.Accepted -> r.sanitized
                    is DisplayNameStaffResult.InvalidFormat -> fail(400, "This name is not allowed")
                }
            if (conn.queryOne("display_name_taken_by_other_character", sanitized, characterId) { true } != null ||
                conn.queryOne("display_name_taken_as_other_login", sanitized, accountId) { true } != null
            ) {
                fail(409, "This name is already in use")
            }
            if (conn.queryOne("display_name_hold_active", sanitized, characterId) { true } != null) {
                fail(409, "This name is still reserved after an earlier name change")
            }
            val oldName =
                try {
                    conn.queryOne("character_display_name_apply", characterId, accountId, sanitized, System.currentTimeMillis(), sanitized) {
                        it.getString("old_name")
                    }
                } catch (e: SQLException) {
                    if (e.sqlState == UNIQUE_VIOLATION) fail(409, "This name is already in use") else throw e
                }
            audit(conn, actor, "character.display_name", accountId) {
                put("characterId", JsonPrimitive(characterId))
                put("from", JsonPrimitive(oldName))
                put("to", JsonPrimitive(sanitized))
            }
            conn.queryList("account_characters", accountId) { rs ->
                CharacterInfo(rs.getLong("id"), rs.getString("display_name"), rs.getInt("plane"), rs.longOrNull("world_id")?.toInt(), rs.isoOrNull("last_login"), rs.longOrNull("online_central_world_id")?.toInt())
            }.first { it.id == characterId }
        }

    fun punish(actor: AdminPrincipal, accountId: Long, request: PunishRequest): AdminResult<PunishmentInfo> {
        validate(request)?.let { return it }
        return dataSource.inAdminTransaction { conn ->
            val target = lockAccount(conn, accountId)
            requireAllowed(AdminPolicy.check(actor.rank, AdminAction.Punish, AdminRank.fromRightsColumn(target.rights)))
            val characterId =
                if (request.scope == "character") {
                    val id = request.characterId ?: fail(400, "Choose a character")
                    if (conn.queryOne("character_belongs_to_account", id, accountId) { true } == null) fail(400, "Character does not belong to this account")
                    id
                } else {
                    null
                }
            val row =
                conn.queryOne(
                    "punishment_insert",
                    request.scope,
                    if (characterId == null) accountId else null,
                    characterId,
                    request.kind,
                    request.expiresAt?.let { Timestamp(it) },
                    request.reason.trim(),
                    request.privateNotes.orEmpty(),
                    request.publicNotes.orEmpty(),
                    actor.username,
                    map = ::punishment,
                )!!
            if (request.scope == "account" && request.kind in BLOCKING_KINDS) sessions.deleteForAccount(accountId, conn)
            audit(conn, actor, "punishment.add", accountId) {
                put("punishmentId", JsonPrimitive(row.id))
                put("kind", JsonPrimitive(request.kind))
                put("scope", JsonPrimitive(request.scope))
                put("reason", JsonPrimitive(request.reason))
            }
            row
        }
    }

    fun setPunishmentStatus(actor: AdminPrincipal, punishmentId: Long, status: String): AdminResult<OkResult> {
        if (status !in STATUSES) return AdminResult.Fail(400, "Unknown status")
        return dataSource.inAdminTransaction { conn ->
            val accountId = conn.queryOne("punishment_target_account", punishmentId) { it.longOrNull("account_id") } ?: fail(404, "Punishment not found")
            val target = lockAccount(conn, accountId)
            requireAllowed(AdminPolicy.check(actor.rank, AdminAction.Punish, AdminRank.fromRightsColumn(target.rights)))
            conn.update("punishment_update_status", status, punishmentId)
            audit(conn, actor, "punishment.status", accountId) {
                put("punishmentId", JsonPrimitive(punishmentId))
                put("status", JsonPrimitive(status))
            }
            OkResult()
        }
    }

    private fun validate(request: PunishRequest): AdminResult.Fail? =
        when {
            request.scope !in SCOPES -> AdminResult.Fail(400, "Unknown scope")
            request.kind !in KINDS -> AdminResult.Fail(400, "Unknown punishment type")
            request.reason.isBlank() -> AdminResult.Fail(400, "A reason is required")
            request.kind.startsWith("temp_") && (request.expiresAt == null || request.expiresAt <= System.currentTimeMillis()) ->
                AdminResult.Fail(400, "A temporary punishment needs an end date in the future")
            request.reason.length > MAX_TEXT || (request.publicNotes?.length ?: 0) > MAX_TEXT || (request.privateNotes?.length ?: 0) > MAX_TEXT ->
                AdminResult.Fail(400, "Text is too long")
            else -> null
        }

    private data class LockedAccount(val id: Long, val username: String, val rights: String?, val forumUserId: Int?)

    private fun lockAccount(conn: Connection, accountId: Long): LockedAccount =
        conn.queryOne("account_by_id_for_update", accountId) { LockedAccount(it.getLong("id"), it.getString("username"), it.getString("rights"), it.longOrNull("forum_user_id")?.toInt()) }
            ?: fail(404, "Account not found")

    /** Serialises owner changes so two concurrent demotions can't both pass the last-owner check. */
    private fun ownerCountLocked(conn: Connection): Int {
        conn.statement("account_lock_owner_setup").use { it.executeQuery().close() }
        return ownerCount(conn).toInt()
    }

    fun kick(actor: AdminPrincipal, accountId: Long, characterId: Long): AdminResult<Unit> {
        AdminPolicy.check(actor.rank, AdminAction.KickPlayer).failOn()?.let { return it }
        return dataSource.inAdminTransaction { conn ->
            conn.queryOne("character_belongs_to_account", characterId, accountId) { true } ?: fail(404, "Character not found")
            conn.queryOne("kick_notify", accountId, characterId) { true }
            audit(conn, actor, "account.kick", accountId) {
                put("characterId", JsonPrimitive(characterId))
            }
            Unit
        }
    }

    private fun requireAllowed(result: PolicyResult) {
        if (result is PolicyResult.Denied) fail(result.status, result.message)
    }

    private fun audit(conn: Connection, actor: AdminPrincipal, action: String, target: Long?, details: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit) {
        audit.insert(conn, actor.accountId, actor.username, action, target, buildJsonObject(details))
    }

    companion object {
        private val NOT_FOUND = AdminResult.Fail(404, "Account not found")
        private val SCOPES = setOf("account", "character")
        private val KINDS = setOf("ban", "temp_ban", "mute", "temp_mute", "locked", "kick")
        private val BLOCKING_KINDS = setOf("ban", "temp_ban", "locked")
        private val STATUSES = setOf("active", "inactive", "squashed")
        private const val MAX_TEXT = 2000

        fun escapeLike(s: String): String = s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

        private fun summary(rs: ResultSet) =
            AccountSummary(
                id = rs.getLong("id"),
                username = rs.getString("username"),
                rank = AdminRank.fromRightsColumn(rs.getString("rights")).name,
                createdAt = rs.isoOrNull("created_at"),
                lastLogin = rs.isoOrNull("last_login"),
                online = rs.getBoolean("online"),
                forumManaged = rs.longOrNull("forum_user_id") != null,
            )

        private fun punishment(rs: ResultSet) =
            PunishmentInfo(
                id = rs.getLong("id"),
                scope = rs.getString("scope"),
                characterId = rs.longOrNull("character_id"),
                kind = rs.getString("kind"),
                issuedAt = rs.isoOrNull("issued_at"),
                expiresAt = rs.isoOrNull("expires_at"),
                reason = rs.getString("reason"),
                issuedBy = rs.getString("issued_by"),
                status = rs.getString("status"),
            )
    }
}

@kotlinx.serialization.Serializable
data class OkResult(val ok: Boolean = true)

fun PolicyResult.failOn(): AdminResult.Fail? = (this as? PolicyResult.Denied)?.let { AdminResult.Fail(it.status, it.message) }

private const val UNIQUE_VIOLATION = "23505"
