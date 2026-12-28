package dev.or2.central.discord

import dev.or2.central.bugs.BugReplies
import dev.or2.central.bugs.BugReport
import dev.or2.central.bugs.BugService
import java.time.Duration
import java.time.Instant
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import net.dv8tion.jda.api.JDA
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.channel.concrete.ForumChannel
import net.dv8tion.jda.api.entities.channel.concrete.ThreadChannel
import net.dv8tion.jda.api.events.message.MessageReceivedEvent
import net.dv8tion.jda.api.events.session.SessionRecreateEvent
import net.dv8tion.jda.api.exceptions.ErrorResponseException
import net.dv8tion.jda.api.exceptions.InsufficientPermissionException
import net.dv8tion.jda.api.hooks.ListenerAdapter
import net.dv8tion.jda.api.requests.ErrorResponse
import net.dv8tion.jda.api.utils.TimeUtil
import org.slf4j.LoggerFactory

internal const val DISCORD_SOURCE = "discord"

data class ThreadMessage(
    val guildId: Long,
    val parentId: Long,
    val threadId: Long,
    val ownerId: Long,
    val messageId: Long,
    val authorId: Long,
    val authorName: String,
    val bot: Boolean,
    val threadTitle: String,
    val text: String,
    val attachments: Int,
)

internal interface BugForum {
    val connected: Boolean

    fun cached(id: Long): BugPost?

    fun active(): List<BugPost>

    /** Last archived first. */
    fun archived(): Sequence<BugPost>
}

internal interface BugPost {
    val id: Long
    val archivedAt: Instant

    fun send(text: String)

    fun starter(): ThreadMessage?

    /** The first messages after the starter, oldest first. */
    fun later(limit: Int): List<ThreadMessage>
}

internal class BugForumUnavailable(message: String) : Exception(message)

/** Reads bug reports from the posts of one forum channel and writes the replies to them. */
class DiscordBugChannel(
    private val guildId: Long,
    private val channelId: Long,
    private val catchUpEvery: Duration = Duration.ofHours(1),
    private val service: () -> BugService,
) : ListenerAdapter(), BugReplies {
    private val log = LoggerFactory.getLogger(DiscordBugChannel::class.java)
    private val catchUpQueued = AtomicBoolean()
    private val repeating = AtomicBoolean()
    private val catchUps =
        Executors.newSingleThreadScheduledExecutor { Thread(it, "discord-bug-catch-up").apply { isDaemon = true } }

    @Volatile private var forum: BugForum? = null

    override fun onMessageReceived(event: MessageReceivedEvent) {
        if (!event.isFromThread) return
        event.message.inThread(event.channel.asThreadChannel())?.let(::handle)
    }

    override fun onSessionRecreate(event: SessionRecreateEvent) = catchUp(event.jda)

    internal fun handle(message: ThreadMessage) {
        if (message.bot || message.guildId != guildId || message.parentId != channelId) return
        val sourceId = message.threadId.toString()
        if (message.messageId == message.threadId) {
            service().submit(
                BugReport(
                    source = DISCORD_SOURCE,
                    sourceId = sourceId,
                    url = "https://discord.com/channels/${message.guildId}/${message.threadId}",
                    reporterId = message.authorId.toString(),
                    reporterName = message.authorName,
                    title = message.threadTitle,
                    body = message.text,
                    attachments = message.attachments,
                ),
            )
        } else if (message.authorId == message.ownerId) {
            service().followUp(
                source = DISCORD_SOURCE,
                sourceId = sourceId,
                authorId = message.authorId.toString(),
                messageId = message.messageId.toString(),
                text = message.text,
                attachments = message.attachments,
            )
        }
    }

    /** Reads the posts the bot may have missed: at once and again every [catchUpEvery], on its own thread. */
    fun catchUp(jda: JDA) = catchUp(JdaBugForum(jda, guildId, channelId))

    internal fun catchUp(forum: BugForum) {
        bind(forum)
        try {
            if (catchUpQueued.compareAndSet(false, true)) {
                catchUps.execute {
                    catchUpQueued.set(false)
                    readLatest()
                }
            }
            if (repeating.compareAndSet(false, true)) {
                val millis = catchUpEvery.toMillis()
                catchUps.scheduleWithFixedDelay(::readLatest, millis, millis, TimeUnit.MILLISECONDS)
            }
        } catch (_: RejectedExecutionException) {
            log.debug("Discord bug catch-up skipped: stopped")
        }
    }

    private fun readLatest() {
        forum?.let(::readPosts)
    }

    internal fun bind(forum: BugForum) {
        this.forum = forum
    }

    fun stop() {
        catchUps.shutdownNow()
        catchUps.awaitTermination(STOP_WAIT.toMillis(), TimeUnit.MILLISECONDS)
    }

    internal fun readPosts(forum: BugForum) {
        val since = Instant.now().minus(CATCH_UP_WINDOW)
        readEach("active") { forum.active().asSequence() }
        readEach("archived") { forum.archived().takeWhile { it.archivedAt >= since } }
    }

    private fun readEach(kind: String, posts: () -> Sequence<BugPost>) {
        if (Thread.currentThread().isInterrupted) return
        try {
            for (post in posts()) {
                readPost(post)
                if (Thread.currentThread().isInterrupted) return
            }
        } catch (e: Throwable) {
            // An uncaught error would silently end the schedule.
            log.warn("Reading {} Discord bug posts failed: {}", kind, describe(e))
        }
    }

    private fun readPost(post: BugPost) {
        try {
            nullOn(ErrorResponse.UNKNOWN_MESSAGE, post::starter)?.let(::handle)
            post.later(MAX_LATER_MESSAGES).forEach(::handle)
        } catch (e: Exception) {
            log.warn("Reading Discord bug post {} failed: {}", post.id, describe(e))
        }
    }

    override fun send(sourceId: String, text: String, messageId: Int, closes: Boolean?): Boolean {
        val forum = checkNotNull(forum) { "Discord bot is not logged in" }
        if (!forum.connected) throw BugForumUnavailable("Discord bot is not connected")
        val post = find(forum, sourceId.toLong()) ?: return false
        return nullOn(ErrorResponse.UNKNOWN_CHANNEL) { post.send(text) } != null
    }

    private fun find(forum: BugForum, id: Long): BugPost? {
        val createdAt = TimeUtil.getTimeCreated(id).toInstant()
        return forum.cached(id)
            ?: forum.active().find { it.id == id }
            ?: forum.archived().takeWhile { it.archivedAt >= createdAt }.find { it.id == id }
            // Unarchived while the search was running.
            ?: forum.cached(id)
    }

    private fun <T> nullOn(expected: ErrorResponse, call: () -> T): T? =
        try {
            call()
        } catch (e: ErrorResponseException) {
            if (e.errorResponse != expected) throw e
            null
        }

    /** Other exceptions may quote message text. */
    private fun describe(e: Throwable): String =
        when (e) {
            is BugForumUnavailable -> e.message.orEmpty()
            is ErrorResponseException -> "Discord error ${e.errorResponse.name}"
            is InsufficientPermissionException -> "missing permission ${e.permission.name}"
            else -> e.javaClass.simpleName
        }

    private companion object {
        const val MAX_LATER_MESSAGES = 100
        val CATCH_UP_WINDOW: Duration = Duration.ofDays(7)
        val STOP_WAIT: Duration = Duration.ofSeconds(5)
    }
}

private class JdaBugForum(
    private val jda: JDA,
    private val guildId: Long,
    private val channelId: Long,
) : BugForum {
    override val connected: Boolean
        get() = jda.status == JDA.Status.CONNECTED

    private fun guild(): Guild =
        jda.getGuildById(guildId) ?: throw BugForumUnavailable("Discord guild $guildId not found")

    private fun forum(): ForumChannel =
        guild().getForumChannelById(channelId)
            ?: throw BugForumUnavailable("Discord forum channel $channelId not found")

    override fun cached(id: Long): BugPost? = jda.getThreadChannelById(id)?.let(::JdaBugPost)

    override fun active(): List<BugPost> {
        val forumId = forum().idLong
        return guild().retrieveActiveThreads().complete()
            .filter { it.parentChannel.idLong == forumId }
            .map(::JdaBugPost)
    }

    override fun archived(): Sequence<BugPost> =
        forum().retrieveArchivedPublicThreadChannels().cache(false).asSequence().map(::JdaBugPost)
}

private class JdaBugPost(private val thread: ThreadChannel) : BugPost {
    override val id = thread.idLong
    override val archivedAt: Instant = thread.timeArchiveInfoLastModified.toInstant()

    override fun send(text: String) {
        thread.sendMessage(text).setAllowedMentions(emptySet()).complete()
    }

    override fun starter(): ThreadMessage? = thread.retrieveStartMessage().complete().inThread(thread)

    override fun later(limit: Int): List<ThreadMessage> =
        thread.getHistoryAfter(id, limit).complete().retrievedHistory.asReversed().mapNotNull { it.inThread(thread) }
}

/** Returns null for system messages, such as the notice of a changed title. */
private fun Message.inThread(thread: ThreadChannel): ThreadMessage? {
    if (type.isSystem) return null
    return ThreadMessage(
        guildId = thread.guild.idLong,
        parentId = thread.parentChannel.idLong,
        threadId = thread.idLong,
        ownerId = thread.ownerIdLong,
        messageId = idLong,
        authorId = author.idLong,
        authorName = author.name,
        bot = author.isBot,
        threadTitle = thread.name,
        text = contentRaw,
        attachments = attachments.size,
    )
}
