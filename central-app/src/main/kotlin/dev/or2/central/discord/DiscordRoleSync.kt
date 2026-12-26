package dev.or2.central.discord

import dev.or2.central.roles.DiscordApplyStatus
import dev.or2.central.roles.DiscordRoleApplier
import dev.or2.central.roles.DiscordRoleInfo
import dev.or2.central.roles.DiscordRoleList
import net.dv8tion.jda.api.JDA
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.exceptions.ErrorResponseException
import net.dv8tion.jda.api.requests.ErrorResponse
import org.slf4j.LoggerFactory

internal interface RoleGuild {
    /** The roles the bot is able to give and take away. */
    fun assignableRoleIds(): Set<Long>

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

    @Volatile private var guild: RoleGuild? = null

    fun bind(jda: JDA) = bind(JdaRoleGuild(jda, guildId))

    internal fun bind(guild: RoleGuild) {
        this.guild = guild
    }

    override fun applyToUser(discordUserId: Long, wanted: Set<Long>, managed: Set<Long>): DiscordApplyStatus {
        val guild = guild ?: return DiscordApplyStatus.BOT_OFFLINE
        return try {
            val member = guild.member(discordUserId) ?: return DiscordApplyStatus.NOT_IN_GUILD
            val assignable = guild.assignableRoleIds()
            val current = member.roleIds
            val skipped = (wanted - current + (current.intersect(managed) - wanted)) - assignable
            if (skipped.isNotEmpty()) {
                log.warn("Discord roles {} of user {} skipped: missing or not assignable", skipped, discordUserId)
            }
            member.replaceRoles(desiredRoles(current, wanted, managed.intersect(assignable), assignable))
            DiscordApplyStatus.APPLIED
        } catch (error: Exception) {
            log.warn("Discord roles for user {} failed: {}", discordUserId, error.message, error)
            DiscordApplyStatus.FAILED
        }
    }

    override fun roles(): DiscordRoleList {
        val roles =
            runCatching { guild?.roles() }
                .onFailure { log.warn("Listing Discord roles failed", it) }
                .getOrNull()
        return DiscordRoleList(available = roles != null, roles = roles.orEmpty())
    }

    companion object {
        /** Roles outside [managed] stay as they are; wanted roles missing from [existing] are skipped. */
        fun desiredRoles(current: Set<Long>, wanted: Set<Long>, managed: Set<Long>, existing: Set<Long>): Set<Long> =
            current - managed + wanted.intersect(existing)
    }
}

private class JdaRoleGuild(private val jda: JDA, private val guildId: Long) : RoleGuild {
    private fun guild(): Guild = checkNotNull(jda.getGuildById(guildId)) { "Discord guild $guildId not found" }

    override fun assignableRoleIds(): Set<Long> {
        // An empty set would count as applied and forget the roles that still have to be removed.
        check(guild().selfMember.hasPermission(Permission.MANAGE_ROLES)) { "Bot lacks the Manage Roles permission" }
        return roles().filter { it.assignable }.map { it.id.toLong() }.toSet()
    }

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
        val self = guild.selfMember
        val mayManage = self.hasPermission(Permission.MANAGE_ROLES)
        return guild.roles
            .filterNot { it.isPublicRole }
            .map { DiscordRoleInfo(it.id, it.name, assignable = mayManage && !it.isManaged && self.canInteract(it)) }
    }

    private companion object {
        val NOT_A_MEMBER = setOf(ErrorResponse.UNKNOWN_MEMBER, ErrorResponse.UNKNOWN_USER)
    }
}
