package dev.or2.central.discord

import dev.or2.central.bugs.BugRuntime
import dev.or2.central.bugs.BugService
import dev.or2.central.bugs.BugStore
import dev.or2.central.bugs.BugTriager
import dev.or2.central.bugs.GitHubIssues
import dev.or2.central.bugs.QwenTriager
import dev.or2.central.config.BugTrackerConfig
import dev.or2.central.config.DiscordRuntimeConfig
import dev.or2.central.db.repositories.SessionRepository
import dev.or2.central.roles.RoleSyncService
import javax.sql.DataSource

object DiscordRuntime {
    fun create(
        config: DiscordRuntimeConfig,
        dataSource: DataSource,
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
        lateinit var bugService: BugService
        val bugChannel =
            if (config.enabled && config.bugs.enabled) {
                DiscordBugChannel(config.guildId, config.bugs.channelId) { bugService }
            } else {
                null
            }
        if (bugChannel != null) bugService = createBugService(config, dataSource, bugChannel)
        val botService =
            DiscordBotService(
                config = config,
                sessionRepository = sessionRepository,
                guildMembers = guildMembers,
                roleSync = roleSync,
                bugChannel = bugChannel,
                onReady = { roleSyncService().reapplyAll() },
            )
        return Components(
            botService = botService,
            roleSync = roleSync,
            bugRuntime = bugChannel?.let { BugRuntime(bugService) },
        )
    }

    private fun createBugService(
        config: DiscordRuntimeConfig,
        dataSource: DataSource,
        bugChannel: DiscordBugChannel,
    ): BugService {
        val bugs = config.bugs
        return BugService(
            store = BugStore(dataSource),
            tracker = GitHubIssues(bugs.githubRepo, bugs.githubToken),
            triager = createTriager(bugs),
            replies = mapOf(DISCORD_SOURCE to bugChannel),
        )
    }

    internal fun createTriager(bugs: BugTrackerConfig): BugTriager? =
        if (bugs.triageEnabled) QwenTriager(bugs.modelUrl, bugs.modelName, bugs.modelKey) else null

    data class Components(
        val botService: DiscordBotService,
        val roleSync: DiscordRoleSync,
        val bugRuntime: BugRuntime?,
    )
}
