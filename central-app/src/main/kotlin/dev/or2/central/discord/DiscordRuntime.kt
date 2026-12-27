package dev.or2.central.discord

import dev.or2.central.config.DiscordRuntimeConfig
import dev.or2.central.db.repositories.SessionRepository
import dev.or2.central.roles.RoleSyncService

object DiscordRuntime {
    fun create(
        config: DiscordRuntimeConfig,
        sessionRepository: SessionRepository,
        // Resolved on use: the service needs [Components.roleSync] to be built first.
        roleSyncService: () -> RoleSyncService,
    ): Components {
        val roleSync = DiscordRoleSync(config.guildId)
        val guildMembers =
            DiscordGuildMembers(
                config.guildId,
                onJoin = { roleSyncService().reapplyForDiscordUser(it) },
                onNicknameChanged = { roleSyncService().reapplyForDiscordUser(it) },
            )
        val botService =
            DiscordBotService(
                config = config,
                sessionRepository = sessionRepository,
                guildMembers = guildMembers,
                roleSync = roleSync,
                onReady = { roleSyncService().reapplyAll() },
            )
        return Components(
            botService = botService,
            roleSync = roleSync,
        )
    }

    data class Components(
        val botService: DiscordBotService,
        val roleSync: DiscordRoleSync,
    )
}
