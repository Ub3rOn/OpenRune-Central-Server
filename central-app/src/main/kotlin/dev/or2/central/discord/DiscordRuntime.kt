package dev.or2.central.discord

import dev.or2.central.config.DiscordRuntimeConfig
import dev.or2.central.db.repositories.SessionRepository
import dev.or2.central.roles.RoleSyncService
import javax.sql.DataSource

object DiscordRuntime {
    fun create(
        dataSource: DataSource,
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
        val linkMessenger = DiscordLinkMessenger(config.buttonPrefix)
        val linkService = DiscordLinkService(dataSource, guildMembers, config)
        val interactionListener =
            DiscordInteractionListener(
                link = linkService,
                messenger = linkMessenger,
                config = config,
            )
        val botService =
            DiscordBotService(
                config = config,
                sessionRepository = sessionRepository,
                interactionListener = interactionListener,
                guildMembers = guildMembers,
                linkMessenger = linkMessenger,
                roleSync = roleSync,
                onReady = { roleSyncService().reapplyAll() },
            )
        return Components(
            linkService = linkService,
            linkMessenger = linkMessenger,
            botService = botService,
            roleSync = roleSync,
        )
    }

    data class Components(
        val linkService: DiscordLinkService,
        val linkMessenger: DiscordLinkMessenger,
        val botService: DiscordBotService,
        val roleSync: DiscordRoleSync,
    )
}
