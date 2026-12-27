package dev.or2.central.discord

import java.util.concurrent.atomic.AtomicBoolean
import net.dv8tion.jda.api.JDA
import net.dv8tion.jda.api.events.guild.member.GuildMemberJoinEvent
import net.dv8tion.jda.api.events.guild.member.update.GuildMemberUpdateNicknameEvent
import net.dv8tion.jda.api.hooks.ListenerAdapter
import org.slf4j.LoggerFactory

class DiscordGuildMembers(
    private val guildId: Long,
    private val onJoin: (Long) -> Unit,
    private val onNicknameChanged: (Long) -> Unit,
) : ListenerAdapter() {
    private val log = LoggerFactory.getLogger(DiscordGuildMembers::class.java)
    private val fullPreloadStarted = AtomicBoolean(false)

    /** Nickname changes are only reported for cached members. */
    fun preloadAllMembersAsync(jda: JDA) {
        if (!fullPreloadStarted.compareAndSet(false, true)) {
            return
        }
        val guild =
            jda.getGuildById(guildId) ?: run {
                log.warn("Discord member preload skipped: guild {} not found", guildId)
                return
            }
        Thread(
            {
                try {
                    val members = guild.loadMembers().get()
                    log.info("Discord member preload finished ({} members, guild={})", members.size, guildId)
                } catch (error: Exception) {
                    log.warn("Discord member preload failed: {} (guild={})", error.message, guildId)
                }
            },
            "discord-member-preload",
        ).apply { isDaemon = true }.start()
    }

    override fun onGuildMemberJoin(event: GuildMemberJoinEvent) {
        if (!matchesGuild(event.guild.idLong)) {
            return
        }
        runCatching { onJoin(event.member.idLong) }
            .onFailure { log.warn("Discord role reapply for joined user {} failed", event.member.idLong, it) }
    }

    override fun onGuildMemberUpdateNickname(event: GuildMemberUpdateNicknameEvent) {
        if (!matchesGuild(event.guild.idLong)) {
            return
        }
        runCatching { onNicknameChanged(event.member.idLong) }
            .onFailure { log.warn("Discord nickname reapply for user {} failed", event.member.idLong, it) }
    }

    private fun matchesGuild(eventGuildId: Long): Boolean = guildId == eventGuildId
}
