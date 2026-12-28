package dev.or2.central.discord

import dev.or2.central.config.BugTrackerConfig
import dev.or2.central.config.DiscordRuntimeConfig
import dev.or2.central.db.repositories.SessionRepository
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import net.dv8tion.jda.api.JDA
import net.dv8tion.jda.api.JDABuilder
import net.dv8tion.jda.api.OnlineStatus
import net.dv8tion.jda.api.entities.Activity
import net.dv8tion.jda.api.requests.GatewayIntent
import net.dv8tion.jda.api.utils.cache.CacheFlag
import net.dv8tion.jda.api.utils.MemberCachePolicy
import org.slf4j.LoggerFactory

internal fun botIntents(bugs: BugTrackerConfig): Set<GatewayIntent> =
    if (bugs.enabled) {
        setOf(GatewayIntent.GUILD_MEMBERS, GatewayIntent.GUILD_MESSAGES, GatewayIntent.MESSAGE_CONTENT)
    } else {
        setOf(GatewayIntent.GUILD_MEMBERS)
    }

class DiscordBotService(
    private val config: DiscordRuntimeConfig,
    private val sessionRepository: SessionRepository,
    private val guildMembers: DiscordGuildMembers,
    private val roleSync: DiscordRoleSync,
    private val bugChannel: DiscordBugChannel?,
    private val onReady: () -> Unit,
) {
    private val log = LoggerFactory.getLogger(DiscordBotService::class.java)
    private var jda: JDA? = null
    internal val intents = botIntents(if (bugChannel != null) config.bugs else BugTrackerConfig())
    private val statusExecutor =
        Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "discord-bot-status").apply { isDaemon = true }
        }

    fun start() {
        if (!config.enabled) {
            log.info("Discord bot disabled (no bot token configured)")
            return
        }

        log.info("Starting Discord bot for guild {}...", config.guildId)
        Thread(
            {
                runCatching { startBotBlocking() }
                    .onFailure { error -> log.warn("Discord bot failed to start: {}", error.message, error) }
            },
            "discord-bot-start",
        ).apply {
            isDaemon = true
            start()
        }
    }

    private fun startBotBlocking() {
        val bot = logIn()
        guildMembers.preloadAllMembersAsync(bot)
        roleSync.bind(bot)
        jda = bot
        bugChannel?.catchUp(bot)
        runCatching(onReady).onFailure { log.warn("Discord role reapply failed", it) }
        updatePresence(bot)
        statusExecutor.scheduleAtFixedRate(
            { runCatching { updatePresence(bot) } },
            30,
            30,
            TimeUnit.SECONDS,
        )
        log.info("Discord bot logged in as {}", bot.selfUser.name)
    }

    private fun logIn(): JDA {
        val builder =
            JDABuilder
                .createDefault(config.botToken, intents)
                .disableCache(
                    CacheFlag.VOICE_STATE,
                    CacheFlag.EMOJI,
                    CacheFlag.STICKER,
                    CacheFlag.SCHEDULED_EVENTS,
                )
                .setMemberCachePolicy(MemberCachePolicy.ALL)
                .addEventListeners(guildMembers)
        if (bugChannel != null) builder.addEventListeners(bugChannel)
        try {
            return builder.build().awaitReady()
        } catch (error: Exception) {
            if (bugChannel != null) {
                log.warn(
                    "Discord bot did not log in. The bug tracker needs the Message Content Intent: " +
                        "check that it is on for this bot in the Discord Developer Portal",
                )
            }
            throw error
        }
    }

    fun stop() {
        statusExecutor.shutdownNow()
        bugChannel?.stop()
        val bot = jda ?: return
        log.info("Shutting down Discord bot...")
        bot.shutdown()
        jda = null
    }

    private fun updatePresence(bot: JDA) {
        val online = sessionRepository.totalOnline()
        val activity =
            if (online == 1) {
                Activity.playing("$online player online")
            } else {
                Activity.playing("$online players online")
            }
        bot.presence.setPresence(OnlineStatus.ONLINE, activity)
    }
}
