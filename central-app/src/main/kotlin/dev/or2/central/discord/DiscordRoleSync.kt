package dev.or2.central.discord

import dev.or2.central.roles.DiscordApplyStatus
import dev.or2.central.roles.DiscordRoleApplier
import dev.or2.central.roles.DiscordRoleInfo
import dev.or2.central.roles.DiscordRoleList
import dev.or2.central.roles.NicknameTarget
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

    val nickname: String?

    /** Why the bot may not change the nickname, or null when it may. */
    val nicknameBlocker: String?

    fun setNickname(value: String?)
}

sealed interface NicknameAction {
    data object Keep : NicknameAction

    data class Change(val value: String?) : NicknameAction
}

/** Gives and removes the forum-managed roles of guild members and sets their nickname. */
class DiscordRoleSync(private val guildId: Long) : DiscordRoleApplier {
    private val log = LoggerFactory.getLogger(DiscordRoleSync::class.java)

    @Volatile private var guild: RoleGuild? = null

    fun bind(jda: JDA) = bind(JdaRoleGuild(jda, guildId))

    internal fun bind(guild: RoleGuild) {
        this.guild = guild
    }

    override fun applyToUser(
        discordUserId: Long,
        wanted: Set<Long>,
        managed: Set<Long>,
        nickname: NicknameTarget,
    ): DiscordApplyStatus {
        val guild = guild ?: return DiscordApplyStatus.BOT_OFFLINE
        return try {
            val member = guild.member(discordUserId) ?: return DiscordApplyStatus.NOT_IN_GUILD
            val assignable = guild.assignableRoleIds()
            val current = member.roleIds
            val skipped = (wanted - current + (current.intersect(managed) - wanted)) - assignable
            if (skipped.isNotEmpty()) {
                log.warn("Discord roles {} of user {} skipped: missing or not assignable", skipped, discordUserId)
            }
            val desired = desiredRoles(current, wanted, managed.intersect(assignable), assignable)
            if (desired != current) member.replaceRoles(desired)
            applyNickname(discordUserId, member, nickname)
            DiscordApplyStatus.APPLIED
        } catch (error: Exception) {
            log.warn("Discord roles for user {} failed: {}", discordUserId, error.message, error)
            DiscordApplyStatus.FAILED
        }
    }

    private fun applyNickname(discordUserId: Long, member: RoleMember, target: NicknameTarget) {
        try {
            val change = nicknameChange(member.nickname, target) as? NicknameAction.Change ?: return
            val blocker = member.nicknameBlocker
            if (blocker != null) {
                log.info("Discord nickname of user {} skipped: {}", discordUserId, blocker)
                return
            }
            member.setNickname(change.value)
        } catch (error: Exception) {
            log.warn(
                "Discord nickname of user {} skipped: {}: {}",
                discordUserId,
                error.javaClass.simpleName,
                error.message,
            )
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

        fun nicknameChange(current: String?, target: NicknameTarget): NicknameAction {
            val name = target.name
            return when {
                name != null ->
                    if (current.equals(name, ignoreCase = true)) NicknameAction.Keep else NicknameAction.Change(name)
                target.clearIfEquals.any { it.equals(current, ignoreCase = true) } -> NicknameAction.Change(null)
                else -> NicknameAction.Keep
            }
        }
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

            override val nickname = member.nickname

            override val nicknameBlocker: String?
                get() =
                    when {
                        member.isOwner -> "guild owner"
                        !guild.selfMember.hasPermission(Permission.NICKNAME_MANAGE) -> "missing Manage Nicknames"
                        !guild.selfMember.canInteract(member) -> "above the bot"
                        else -> null
                    }

            override fun setNickname(value: String?) {
                guild.modifyNickname(member, value).complete()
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
