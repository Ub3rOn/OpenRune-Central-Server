package dev.or2.central.roles

import dev.or2.central.account.Rights
import dev.or2.central.admin.AdminRank
import dev.or2.central.admin.forumRightsColumn
import dev.or2.central.admin.inTransaction
import dev.or2.central.registration.RegistrationFailure
import dev.or2.sql.OpenRuneSql
import java.sql.Connection
import java.sql.ResultSet
import javax.sql.DataSource
import org.slf4j.LoggerFactory

/** Stores the rank and Discord roles the forum wants for an account and hands the roles to [applier]. */
class RoleSyncService(
    private val dataSource: DataSource,
    private val applier: DiscordRoleApplier,
) {
    private val log = LoggerFactory.getLogger(RoleSyncService::class.java)

    fun set(forumUserId: Int, request: RoleRequest): RoleResult {
        val change = change(request.rank, request.discordRoles, request.managedDiscordRoles)
        val handover =
            store(forumUserId, change)
                ?: throw RegistrationFailure(404, "unknown_account", "Account not found")
        val status =
            runCatching {
                with(handover) { applier.apply(discordUserId, wanted, managed, previousDiscordUserId) }
            }.getOrElse {
                log.warn("Applying Discord roles of account {} failed", handover.accountId, it)
                DiscordApplyStatus.FAILED
            }
        record(handover, status)
        return RoleResult(request.rank, status.wire)
    }

    fun batch(request: RoleBatchRequest): RoleBatchResult {
        if (request.accounts.size > MAX_BATCH) {
            throw RegistrationFailure(400, "batch_too_large", "At most $MAX_BATCH accounts per request")
        }
        // Everything is validated before the first write, so a bad request changes nothing.
        val changes =
            request.accounts.map { it.forumUserId to change(it.rank, it.discordRoles, request.managedDiscordRoles) }
        var updated = 0
        val unknown = mutableListOf<Int>()
        for ((forumUserId, change) in changes) {
            val handover = store(forumUserId, change)
            if (handover == null) {
                unknown += forumUserId
                continue
            }
            updated++
            enqueue(handover)
        }
        return RoleBatchResult(updated, unknown, discordQueued = updated)
    }

    /** Hands the stored roles of one account to the applier again, e.g. after its Discord link changed. */
    fun reapply(accountId: Long) {
        val handover =
            dataSource.inTransaction { conn ->
                val account = conn.queryOne("account_for_update", accountId) { it.account() } ?: return@inTransaction null
                val stored = conn.storedRoles(account.id) ?: return@inTransaction null
                conn.saveRoles(account, stored.wanted, stored.managed, stored.appliedDiscordId)
            }
        handover?.let(::enqueue)
    }

    fun reapplyAll() {
        reapplyEach(dataSource.inTransaction { conn -> conn.queryList("roles_account_ids") { it.getLong(1) } })
    }

    fun reapplyForDiscordUser(discordUserId: Long) {
        reapplyEach(
            dataSource.inTransaction { conn ->
                conn.queryList("roles_account_ids_by_discord", discordUserId.toString()) { it.getLong(1) }
            },
        )
    }

    private fun reapplyEach(accountIds: List<Long>) {
        for (accountId in accountIds) {
            runCatching { reapply(accountId) }
                .onFailure { log.warn("Reapplying Discord roles of account {} failed", accountId, it) }
        }
    }

    /** Returns null when no account belongs to [forumUserId]. */
    private fun store(forumUserId: Int, change: Change): Handover? =
        dataSource.inTransaction { conn ->
            val account =
                conn.queryOne("account_for_update_by_forum", forumUserId) { it.account() }
                    ?: return@inTransaction null
            val rights = forumRightsColumn(change.rank, account.rights)
            val before = Rights.fromRightsColumn(account.rights)
            val after = Rights.fromRightsColumn(rights)
            if (rights != account.rights) conn.update("account_set_rights", rights, account.id)
            if (after.isLowerThan(before)) conn.queryOne("kick_notify", account.id) { }
            if (after != before) log.info("Forum rank of account {} changed from {} to {}", account.id, before, after)
            conn.saveRoles(account, change.wanted, change.managed, conn.storedRoles(account.id)?.appliedDiscordId)
        }

    private fun Connection.storedRoles(accountId: Long): StoredRoles? =
        queryOne("roles_select", accountId) {
            StoredRoles(it.roleIds(1), it.roleIds(2), it.getString(3)?.toLongOrNull())
        }

    private fun Connection.saveRoles(
        account: Account,
        wanted: Set<Long>,
        managed: Set<Long>,
        previousDiscordUserId: Long?,
    ): Handover {
        update("roles_upsert", account.id, textArray(wanted), textArray(managed))
        return Handover(account.id, account.discordId, wanted, managed, previousDiscordUserId)
    }

    private fun enqueue(handover: Handover) {
        runCatching {
            with(handover) {
                applier.enqueue(discordUserId, wanted, managed, previousDiscordUserId) { record(handover, it) }
            }
        }.onFailure { log.warn("Queueing Discord roles of account {} failed", handover.accountId, it) }
    }

    /**
     * Remembers who was given the roles, so a later unlink knows whom to clean up. After a failed
     * attempt the old value stays.
     */
    private fun record(handover: Handover, status: DiscordApplyStatus) {
        if (status !in SETTLED) return
        runCatching {
            dataSource.inTransaction { conn ->
                conn.update("roles_set_applied", handover.discordUserId?.toString(), handover.accountId)
            }
        }.onFailure { log.warn("Recording Discord roles of account {} failed", handover.accountId, it) }
    }

    private fun change(rank: String, wanted: List<String>, managed: List<String>): Change {
        val adminRank =
            when (rank) {
                "NONE" -> AdminRank.PLAYER
                "MOD" -> AdminRank.MOD
                "ADMIN" -> AdminRank.ADMIN
                else -> throw RegistrationFailure(400, "invalid_rank", "Rank must be NONE, MOD or ADMIN")
            }
        val managedIds = managed.map(::roleId).toSet()
        val wantedIds = wanted.map(::roleId).toSet()
        if (!managedIds.containsAll(wantedIds)) throw invalidRoles()
        return Change(adminRank, wantedIds, managedIds)
    }

    private fun roleId(raw: String): Long =
        raw.takeIf { id -> id.all { it in '0'..'9' } }?.toLongOrNull() ?: throw invalidRoles()

    private fun invalidRoles() = RegistrationFailure(400, "invalid_roles", "Invalid Discord role list")

    private class Change(val rank: AdminRank, val wanted: Set<Long>, val managed: Set<Long>)

    private class Account(val id: Long, val rights: String, val discordId: Long?)

    private class StoredRoles(val wanted: Set<Long>, val managed: Set<Long>, val appliedDiscordId: Long?)

    private class Handover(
        val accountId: Long,
        val discordUserId: Long?,
        val wanted: Set<Long>,
        val managed: Set<Long>,
        val previousDiscordUserId: Long?,
    )

    private fun ResultSet.account() = Account(getLong(1), getString(2).orEmpty(), getString(3)?.toLongOrNull())

    private fun ResultSet.roleIds(column: Int): Set<Long> =
        (getArray(column).array as Array<*>).map { (it as String).toLong() }.toSet()

    private fun Connection.textArray(ids: Set<Long>) =
        createArrayOf("text", ids.sorted().map { it.toString() }.toTypedArray())

    private companion object {
        const val MAX_BATCH = 100
        val SETTLED =
            setOf(DiscordApplyStatus.APPLIED, DiscordApplyStatus.NOT_LINKED, DiscordApplyStatus.NOT_IN_GUILD)
    }
}

private fun Connection.prepare(name: String, params: Array<out Any?>) =
    prepareStatement(OpenRuneSql.text("central/roles/$name.sql")).also { ps ->
        params.forEachIndexed { i, value -> ps.setObject(i + 1, value) }
    }

private fun <T> Connection.queryList(name: String, vararg params: Any?, map: (ResultSet) -> T): List<T> =
    prepare(name, params).use { ps ->
        ps.executeQuery().use { rs -> buildList { while (rs.next()) add(map(rs)) } }
    }

private fun <T> Connection.queryOne(name: String, vararg params: Any?, map: (ResultSet) -> T): T? =
    queryList(name, *params, map = map).firstOrNull()

private fun Connection.update(name: String, vararg params: Any?): Int = prepare(name, params).use { it.executeUpdate() }
