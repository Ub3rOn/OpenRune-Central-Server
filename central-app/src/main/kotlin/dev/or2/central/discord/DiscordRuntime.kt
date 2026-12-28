package dev.or2.central.discord

import dev.or2.central.bugs.BugReplies
import dev.or2.central.bugs.BugRuntime
import dev.or2.central.bugs.BugService
import dev.or2.central.bugs.BugStore
import dev.or2.central.bugs.BugTriager
import dev.or2.central.bugs.ForumBugs
import dev.or2.central.bugs.GitHubIssues
import dev.or2.central.bugs.QwenTriager
import dev.or2.central.config.BugTrackerConfig
import dev.or2.central.config.DiscordRuntimeConfig
import dev.or2.central.db.repositories.SessionRepository
import dev.or2.central.roles.RoleSyncService
import javax.sql.DataSource
import org.slf4j.LoggerFactory

object DiscordRuntime {
    private val log = LoggerFactory.getLogger(DiscordRuntime::class.java)

    fun create(
        config: DiscordRuntimeConfig,
        dataSource: DataSource,
        sessionRepository: SessionRepository,
        newBugService: (DiscordRuntimeConfig, DataSource, Map<String, BugReplies>) -> BugService =
            ::createBugService,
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
        val bugTracker =
            if (config.enabled && config.bugs.enabled) {
                createBugTracker(config, dataSource, newBugService)
            } else {
                null
            }
        val botService =
            DiscordBotService(
                config = config,
                sessionRepository = sessionRepository,
                guildMembers = guildMembers,
                roleSync = roleSync,
                bugChannel = bugTracker?.channel,
                onReady = { roleSyncService().reapplyAll() },
            )
        return Components(
            botService = botService,
            roleSync = roleSync,
            bugRuntime = bugTracker?.runtime,
        )
    }

    private class Tracker(val channel: DiscordBugChannel, val runtime: BugRuntime)

    /** The bug tracker is optional, so a failure here must not stop Central. */
    private fun createBugTracker(
        config: DiscordRuntimeConfig,
        dataSource: DataSource,
        newBugService: (DiscordRuntimeConfig, DataSource, Map<String, BugReplies>) -> BugService,
    ): Tracker? =
        try {
            lateinit var service: BugService
            val channel = DiscordBugChannel(config.guildId, config.bugs.channelId) { service }
            val bugs = config.bugs
            val forum = if (bugs.forumEnabled) ForumBugs(bugs.forumUrl, bugs.forumSecret) { service } else null
            val replies = mapOf(DISCORD_SOURCE to channel, ForumBugs.FORUM_SOURCE to forum)
            service =
                newBugService(config, dataSource, replies.mapNotNull { (source, to) -> to?.let { source to it } }.toMap())
            Tracker(channel, BugRuntime(service, forum))
        } catch (e: Exception) {
            log.warn("Bug tracker not started: {}", e.javaClass.simpleName)
            null
        }

    private fun createBugService(
        config: DiscordRuntimeConfig,
        dataSource: DataSource,
        replies: Map<String, BugReplies>,
    ): BugService {
        val bugs = config.bugs
        return BugService(
            store = BugStore(dataSource),
            tracker = GitHubIssues(bugs.githubRepo, bugs.githubToken),
            triager = createTriager(bugs),
            replies = replies,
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
