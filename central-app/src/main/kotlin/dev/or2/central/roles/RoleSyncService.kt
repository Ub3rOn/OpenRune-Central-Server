package dev.or2.central.roles

import dev.or2.central.account.Rights
import dev.or2.central.admin.AdminRank
import dev.or2.central.admin.forumRightsColumn
import dev.or2.central.admin.inTransaction
import dev.or2.central.registration.RegistrationFailure
import dev.or2.sql.OpenRuneSql
import java.sql.Connection
import java.sql.ResultSet
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicLong
import javax.sql.DataSource
import org.slf4j.LoggerFactory

/**
 * Stores the rank and Discord roles the forum wants for an account and keeps Discord in line with
 * them, nickname included. All Discord work runs on one thread as "sync Discord user D" jobs, which
 * read the database when they run, so a job that waited in the queue never applies outdated roles. A
 * job that ends FAILED is run again later, since nothing else would take the roles of a demoted
 * member away.
 */
class RoleSyncService(
    private val dataSource: DataSource,
    private val applier: DiscordRoleApplier,
    private val waitMillis: Long = 2_000,
    private val retryLater: (delayMinutes: Long, task: Runnable) -> Unit = retryTimer(),
) {
    private val log = LoggerFactory.getLogger(RoleSyncService::class.java)
    private val queue =
        Executors.newSingleThreadExecutor { Thread(it, "discord-role-sync").apply { isDaemon = true } }
    private val pending = ConcurrentHashMap<Long, CompletableFuture<DiscordApplyStatus>>()
    private val scheduled = AtomicLong()
    /** Failing Discord users; only touched on the queue thread. */
    private val retries = HashMap<Long, Retry>()

    fun set(forumUserId: Int, request: RoleRequest): RoleResult {
        val change = change(request.rank, request.discordRoles, request.managedDiscordRoles)
        val link =
            store(forumUserId, change)
                ?: throw RegistrationFailure(404, "unknown_account", "Account not found")
        val job = schedule(link)
        return RoleResult(request.rank, (job?.let(::await) ?: DiscordApplyStatus.NOT_LINKED).wire)
    }

    fun batch(request: RoleBatchRequest): RoleBatchResult {
        if (request.accounts.size > MAX_BATCH) {
            throw RegistrationFailure(400, "batch_too_large", "At most $MAX_BATCH accounts per request")
        }
        // Everything is validated before the first write, so a bad request changes nothing.
        val changes =
            request.accounts.map { it.forumUserId to change(it.rank, it.discordRoles, request.managedDiscordRoles) }
        var updated = 0
        var queued = 0
        val unknown = mutableListOf<Int>()
        for ((forumUserId, change) in changes) {
            val link = store(forumUserId, change)
            if (link == null) {
                unknown += forumUserId
                continue
            }
            updated++
            if (link.discordId != null || link.appliedDiscordId != null) queued++
            schedule(link)
        }
        return RoleBatchResult(updated, unknown, discordQueued = queued)
    }

    /** Syncs the Discord users of one account again, e.g. after its Discord link changed. */
    fun reapply(accountId: Long) {
        val link =
            dataSource.inTransaction { conn ->
                val account = conn.queryOne("account_for_update", accountId) { it.account() } ?: return@inTransaction null
                val stored = conn.storedRoles(account.id) ?: return@inTransaction null
                Link(account.discordId, stored.appliedDiscordId)
            }
        link?.let(::schedule)
    }

    fun reapplyForDiscordUser(discordUserId: Long) {
        schedule(discordUserId)
    }

    fun reapplyAll() {
        dataSource
            .inTransaction { conn -> conn.queryList("roles_discord_user_ids") { it.getString(1)?.toLongOrNull() } }
            .filterNotNull()
            .forEach(::schedule)
    }

    /** Waits until no job is queued or running. */
    internal fun awaitIdle() {
        do {
            val seen = scheduled.get()
            queue.submit {}.get()
        } while (scheduled.get() != seen)
    }

    /** Returns null when no account belongs to [forumUserId]. */
    private fun store(forumUserId: Int, change: Change): Link? =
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
            conn.update("roles_upsert", account.id, conn.textArray(change.wanted), conn.textArray(change.managed))
            Link(account.discordId, conn.storedRoles(account.id)?.appliedDiscordId)
        }

    /** Returns the job of the linked Discord user, or null when the account has none. */
    private fun schedule(link: Link): CompletableFuture<DiscordApplyStatus>? {
        if (link.appliedDiscordId != null && link.appliedDiscordId != link.discordId) {
            schedule(link.appliedDiscordId)
        }
        return link.discordId?.let(::schedule)
    }

    private fun schedule(discordUserId: Long): CompletableFuture<DiscordApplyStatus> =
        pending.computeIfAbsent(discordUserId) { id ->
            val job = CompletableFuture<DiscordApplyStatus>()
            queue.execute {
                // Removed before the database is read: a later change needs a job of its own.
                pending.remove(id)
                val status =
                    runCatching { sync(id) }.getOrElse {
                        log.warn("Syncing Discord user {} failed", id, it)
                        DiscordApplyStatus.FAILED
                    }
                planRetry(id, status)
                job.complete(status)
            }
            scheduled.incrementAndGet()
            job
        }

    private fun planRetry(discordUserId: Long, status: DiscordApplyStatus) {
        if (status == DiscordApplyStatus.APPLIED || status == DiscordApplyStatus.NOT_IN_GUILD) {
            retries.remove(discordUserId)
        }
        if (status != DiscordApplyStatus.FAILED) return
        val retry = retries.getOrPut(discordUserId) { Retry() }
        if (retry.waiting) return
        retry.waiting = true
        val delay = RETRY_MINUTES[retry.attempts]
        retry.attempts = minOf(retry.attempts + 1, RETRY_MINUTES.lastIndex)
        retryLater(delay) {
            queue.execute {
                // A success in the meantime removed the entry, which cancels this retry.
                if (retries[discordUserId] === retry) {
                    retry.waiting = false
                    schedule(discordUserId)
                }
            }
        }
    }

    private fun await(job: CompletableFuture<DiscordApplyStatus>): DiscordApplyStatus =
        try {
            job.get(waitMillis, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            DiscordApplyStatus.QUEUED
        }

    /**
     * Syncs [discordUserId] and every Discord user tied to it through an account that moved from one
     * to the other. Users that lose an account go first, and applied_discord_id only changes once all
     * of them are done, so it never forgets a user who still holds roles.
     */
    private fun sync(discordUserId: Long): DiscordApplyStatus {
        val users = dataSource.inTransaction { conn -> conn.connectedUsers(discordUserId) }
        // No account is or was tied to this user, e.g. someone without a game account joining the guild.
        if (users.getValue(discordUserId).isEmpty()) return DiscordApplyStatus.APPLIED
        val losingFirst =
            users.entries.sortedByDescending { (user, rows) ->
                rows.any { it.appliedDiscordId == user && it.discordId != user }
            }
        val outcomes = mutableMapOf<Long, DiscordApplyStatus>()
        for ((user, rows) in losingFirst) {
            val wanted = rows.filter { it.discordId == user }.flatMap { it.wanted }.toSet()
            val managed = rows.flatMap { it.managed + it.strip }.toSet()
            val status = applier.applyToUser(user, wanted, managed, nicknameFor(user, rows))
            if (status != DiscordApplyStatus.APPLIED && status != DiscordApplyStatus.NOT_IN_GUILD) return status
            outcomes[user] = status
        }
        record(users.values.flatten().distinctBy { it.accountId }.sortedBy { it.accountId })
        return outcomes.getValue(discordUserId)
    }

    private fun nicknameFor(user: Long, rows: List<SyncRow>): NicknameTarget {
        // Rows are ordered by account id, so the lowest one wins a tie in rank.
        val name =
            rows
                .filter { it.discordId == user && !it.displayName.isNullOrBlank() }
                .maxByOrNull { Rights.fromRightsColumn(it.rights).level }
                ?.displayName
        val left =
            rows
                .filter { it.appliedDiscordId == user && it.discordId != user }
                .mapNotNull { row -> row.displayName?.takeIf { it.isNotBlank() } }
        return NicknameTarget(name, left.toSet())
    }

    private fun Connection.connectedUsers(start: Long): Map<Long, List<SyncRow>> {
        val users = linkedMapOf<Long, List<SyncRow>>()
        val todo = ArrayDeque(listOf(start))
        while (todo.isNotEmpty()) {
            val user = todo.removeFirst()
            if (user in users) continue
            val rows =
                queryList("roles_by_discord", user.toString(), user.toString()) {
                    SyncRow(
                        accountId = it.getLong(1),
                        wanted = it.roleIds(2),
                        managed = it.roleIds(3),
                        discordId = it.getString(4)?.toLongOrNull(),
                        appliedDiscordId = it.getString(5)?.toLongOrNull(),
                        strip = it.roleIds(6),
                        updatedAt = it.getString(7),
                        rights = it.getString(8).orEmpty(),
                        displayName = it.getString(9),
                    )
                }
            users[user] = rows
            rows.forEach { todo.addAll(listOfNotNull(it.discordId, it.appliedDiscordId)) }
        }
        return users
    }

    private fun record(rows: List<SyncRow>) {
        val movedMeanwhile =
            dataSource.inTransaction { conn ->
                rows.mapNotNull { row ->
                    // The lock makes a link change either visible here or see the value written here.
                    val account = conn.queryOne("account_for_update", row.accountId) { it.account() }
                    conn.update("roles_set_applied", row.discordId?.toString(), row.accountId)
                    // A save made while this job ran keeps its dropped roles for the job it queued.
                    conn.update("roles_clear_strip", row.accountId, row.updatedAt)
                    row.discordId?.takeIf { account != null && account.discordId != it }
                }
            }
        movedMeanwhile.forEach(::schedule)
    }

    private fun Connection.storedRoles(accountId: Long): StoredRoles? =
        queryOne("roles_select", accountId) {
            StoredRoles(it.roleIds(1), it.roleIds(2), it.getString(3)?.toLongOrNull())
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

    private class Retry(var attempts: Int = 0, var waiting: Boolean = false)

    private class Change(val rank: AdminRank, val wanted: Set<Long>, val managed: Set<Long>)

    private class Account(val id: Long, val rights: String, val discordId: Long?)

    private class StoredRoles(val wanted: Set<Long>, val managed: Set<Long>, val appliedDiscordId: Long?)

    private class Link(val discordId: Long?, val appliedDiscordId: Long?)

    private class SyncRow(
        val accountId: Long,
        val wanted: Set<Long>,
        val managed: Set<Long>,
        val discordId: Long?,
        val appliedDiscordId: Long?,
        val strip: Set<Long>,
        val updatedAt: String,
        val rights: String,
        val displayName: String?,
    )

    private fun ResultSet.account() = Account(getLong(1), getString(2).orEmpty(), getString(3)?.toLongOrNull())

    private fun ResultSet.roleIds(column: Int): Set<Long> =
        (getArray(column).array as Array<*>).map { (it as String).toLong() }.toSet()

    private fun Connection.textArray(ids: Set<Long>) =
        createArrayOf("text", ids.sorted().map { it.toString() }.toTypedArray())

    private companion object {
        const val MAX_BATCH = 100
        val RETRY_MINUTES = longArrayOf(1, 5, 15, 60)

        fun retryTimer(): (Long, Runnable) -> Unit {
            val timer =
                Executors.newSingleThreadScheduledExecutor {
                    Thread(it, "discord-role-retry").apply { isDaemon = true }
                }
            return { minutes, task -> timer.schedule(task, minutes, TimeUnit.MINUTES) }
        }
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
