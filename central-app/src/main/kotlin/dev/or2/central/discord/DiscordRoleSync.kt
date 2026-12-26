package dev.or2.central.discord

import dev.or2.central.roles.DiscordApplyStatus
import dev.or2.central.roles.DiscordRoleApplier
import dev.or2.central.roles.DiscordRoleInfo
import dev.or2.central.roles.DiscordRoleList
import java.util.concurrent.Executors
import net.dv8tion.jda.api.JDA
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.exceptions.ErrorResponseException
import net.dv8tion.jda.api.requests.ErrorResponse
import org.slf4j.LoggerFactory

internal interface RoleGuild {
    fun existingRoleIds(): Set<Long>

    /** Returns null when the user is not in the guild. */
    fun member(userId: Long): RoleMember?

    fun roles(): List<DiscordRoleInfo>
}

internal interface RoleMember {
    val roleIds: Set<Long>

    fun replaceRoles(ids: Set<Long>)
}

/** Gives and removes the forum-managed roles of guild members. */
class DiscordRoleSync(private val guildId: Long) : DiscordRoleApplier {
    private val log = LoggerFactory.getLogger(DiscordRoleSync::class.java)
    private val queue =
        Executors.newSingleThreadExecutor { Thread(it, "discord-role-sync").apply { isDaemon = true } }

    @Volatile private var guild: RoleGuild? = null

    fun bind(jda: JDA) = bind(JdaRoleGuild(jda, guildId))

    internal fun bind(guild: RoleGuild) {
        this.guild = guild
    }

    override fun apply(
        discordUserId: Long?,
        wanted: Set<Long>,
        managed: Set<Long>,
        previousDiscordUserId: Long?,
    ): DiscordApplyStatus {
        val guild = guild ?: return DiscordApplyStatus.BOT_OFFLINE
        return try {
            // The previous user goes first: if that fails, the caller still knows whom to clean up.
            if (previousDiscordUserId != null && previousDiscordUserId != discordUserId) {
                guild.setRoles(previousDiscordUserId, emptySet(), managed)
            }
            when {
                discordUserId == null -> DiscordApplyStatus.NOT_LINKED
                guild.setRoles(discordUserId, wanted, managed) -> DiscordApplyStatus.APPLIED
                else -> DiscordApplyStatus.NOT_IN_GUILD
            }
        } catch (error: Exception) {
            log.warn("Discord roles for user {} failed: {}", discordUserId ?: previousDiscordUserId, error.message, error)
            DiscordApplyStatus.FAILED
        }
    }

    override fun enqueue(
        discordUserId: Long?,
        wanted: Set<Long>,
        managed: Set<Long>,
        previousDiscordUserId: Long?,
        onDone: (DiscordApplyStatus) -> Unit,
    ) {
        queue.execute {
            val status = apply(discordUserId, wanted, managed, previousDiscordUserId)
            runCatching { onDone(status) }
                .onFailure { log.warn("Recording Discord roles for user {} failed", discordUserId, it) }
        }
    }

    override fun roles(): DiscordRoleList {
        val roles =
            runCatching { guild?.roles() }
                .onFailure { log.warn("Listing Discord roles failed", it) }
                .getOrNull()
        return DiscordRoleList(available = roles != null, roles = roles.orEmpty())
    }

    /** Returns false when the user is not in the guild. */
    private fun RoleGuild.setRoles(userId: Long, wanted: Set<Long>, managed: Set<Long>): Boolean {
        val member = member(userId) ?: return false
        member.replaceRoles(desiredRoles(member.roleIds, wanted, managed, existingRoleIds()))
        return true
    }

    companion object {
        /** Roles outside [managed] stay as they are; wanted roles missing from [existing] are skipped. */
        fun desiredRoles(current: Set<Long>, wanted: Set<Long>, managed: Set<Long>, existing: Set<Long>): Set<Long> =
            current - managed + wanted.intersect(existing)
    }
}

private class JdaRoleGuild(private val jda: JDA, private val guildId: Long) : RoleGuild {
    private fun guild(): Guild = checkNotNull(jda.getGuildById(guildId)) { "Discord guild $guildId not found" }

    override fun existingRoleIds() = guild().roles.map { it.idLong }.toSet()

    override fun member(userId: Long): RoleMember? {
        val guild = guild()
        val member =
            try {
                // A cached member can lag behind our own changes, and the role list is replaced as a whole.
                guild.retrieveMemberById(userId).useCache(false).complete()
            } catch (error: ErrorResponseException) {
                if (error.errorResponse in NOT_A_MEMBER) return null
                throw error
            }
        return object : RoleMember {
            override val roleIds = member.roles.map { it.idLong }.toSet()

            override fun replaceRoles(ids: Set<Long>) {
                guild.modifyMemberRoles(member, ids.mapNotNull(guild::getRoleById)).complete()
            }
        }
    }

    override fun roles(): List<DiscordRoleInfo> {
        val guild = guild()
        return guild.roles
            .filterNot { it.isPublicRole }
            .map { DiscordRoleInfo(it.id, it.name, assignable = !it.isManaged && guild.selfMember.canInteract(it)) }
    }

    private companion object {
        val NOT_A_MEMBER = setOf(ErrorResponse.UNKNOWN_MEMBER, ErrorResponse.UNKNOWN_USER)
    }
}
