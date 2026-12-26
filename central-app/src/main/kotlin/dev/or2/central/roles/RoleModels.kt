package dev.or2.central.roles

import kotlinx.serialization.Serializable

@Serializable
data class RoleRequest(val rank: String, val discordRoles: List<String>, val managedDiscordRoles: List<String>)

@Serializable
data class RoleResult(val rank: String, val discord: String)

@Serializable
data class RoleBatchAccount(val forumUserId: Int, val rank: String, val discordRoles: List<String>)

@Serializable
data class RoleBatchRequest(val managedDiscordRoles: List<String>, val accounts: List<RoleBatchAccount>)

@Serializable
data class RoleBatchResult(val updated: Int, val unknown: List<Int>, val discordQueued: Int)

enum class DiscordApplyStatus(val wire: String) {
    APPLIED("applied"),
    NOT_LINKED("not_linked"),
    NOT_IN_GUILD("not_in_guild"),
    BOT_OFFLINE("bot_offline"),
    FAILED("failed"),
    QUEUED("queued"),
}

@Serializable
data class DiscordRoleInfo(val id: String, val name: String, val assignable: Boolean)

@Serializable
data class DiscordRoleList(val available: Boolean, val roles: List<DiscordRoleInfo>)

/** The server nickname to set, or else the ones to take away because the account left this user. */
data class NicknameTarget(val name: String?, val clearIfEquals: Set<String>) {
    companion object {
        val NONE = NicknameTarget(null, emptySet())
    }
}

interface DiscordRoleApplier {
    /**
     * Gives [discordUserId] the [wanted] roles, takes away the other [managed] ones and updates the
     * [nickname]. The status is about the roles only. Only called from the role thread of
     * [RoleSyncService].
     */
    fun applyToUser(
        discordUserId: Long,
        wanted: Set<Long>,
        managed: Set<Long>,
        nickname: NicknameTarget = NicknameTarget.NONE,
    ): DiscordApplyStatus

    fun roles(): DiscordRoleList
}

object NoDiscordRoles : DiscordRoleApplier {
    override fun applyToUser(discordUserId: Long, wanted: Set<Long>, managed: Set<Long>, nickname: NicknameTarget) =
        DiscordApplyStatus.BOT_OFFLINE

    override fun roles() = DiscordRoleList(available = false, roles = emptyList())
}
