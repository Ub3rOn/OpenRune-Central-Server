package dev.or2.central.discord

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import dev.or2.central.admin.AdminTestDb
import dev.or2.central.bugs.BugService
import dev.or2.central.bugs.BugStore
import dev.or2.central.bugs.GitHubIssues
import dev.or2.central.config.BugTrackerConfig
import dev.or2.central.config.DiscordRuntimeConfig
import dev.or2.central.db.repositories.SessionRepository
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import net.dv8tion.jda.api.exceptions.ErrorResponseException
import net.dv8tion.jda.api.requests.ErrorResponse
import net.dv8tion.jda.api.requests.GatewayIntent
import net.dv8tion.jda.api.requests.Response
import org.slf4j.LoggerFactory

private const val GUILD = 1L
private const val FORUM = 2L
private const val OWNER = 3L
private const val DISCORD_EPOCH = 1420070400000L

private val NOW: Instant = Instant.now()
private val POST = snowflake(daysAgo(30))

private fun daysAgo(days: Long): Instant = NOW.minusSeconds(days * 86_400)

private fun snowflake(at: Instant): Long = (at.toEpochMilli() - DISCORD_EPOCH) shl 22

private fun discordError(error: ErrorResponse) =
    ErrorResponseException.create(error, Response(IOException(), emptySet()))

private fun message(threadId: Long, messageId: Long = threadId, text: String = "Text $messageId") =
    ThreadMessage(
        guildId = GUILD,
        parentId = FORUM,
        threadId = threadId,
        ownerId = OWNER,
        messageId = messageId,
        authorId = OWNER,
        authorName = "Reporter",
        bot = false,
        threadTitle = "Title $threadId",
        text = text,
        attachments = 1,
    )

private class FakePost(
    override val id: Long,
    override val archivedAt: Instant = NOW,
    private val later: List<ThreadMessage> = emptyList(),
    private val starterError: ErrorResponse? = null,
    private val sendError: Exception? = null,
) : BugPost {
    val sent = mutableListOf<String>()

    override fun send(text: String) {
        sendError?.let { throw it }
        sent += text
    }

    override fun starter(): ThreadMessage {
        starterError?.let { throw discordError(it) }
        return message(id)
    }

    override fun later(limit: Int) = later.take(limit)
}

private class FakeForum(
    private val cached: List<FakePost> = emptyList(),
    private val active: List<FakePost> = emptyList(),
    private val archived: List<FakePost> = emptyList(),
    override val connected: Boolean = true,
    private val listingError: Exception? = null,
    private val archiveError: Exception? = null,
    private val onActive: () -> Unit = {},
) : BugForum {
    val walked = CopyOnWriteArrayList<Long>()
    var unarchived: FakePost? = null

    override fun cached(id: Long) = (cached + listOfNotNull(unarchived)).find { it.id == id }

    override fun active(): List<BugPost> {
        onActive()
        listingError?.let { throw it }
        return active
    }

    override fun archived() = sequence {
        for (post in archived) {
            walked += post.id
            yield(post)
        }
        archiveError?.let { throw it }
    }
}

class DiscordBugChannelTest {
    private val service =
        BugService(
            BugStore(AdminTestDb.dataSource),
            GitHubIssues("owner/repo", "tok-1", "http://127.0.0.1:1"),
            null,
            emptyMap(),
        )
    private val channel = DiscordBugChannel(GUILD, FORUM) { service }
    private val logger = LoggerFactory.getLogger(DiscordBugChannel::class.java) as Logger
    private val logs = ListAppender<ILoggingEvent>()

    @BeforeTest
    fun reset() {
        AdminTestDb.reset()
        logger.isAdditive = false
        logger.addAppender(logs.apply { start() })
    }

    @AfterTest
    fun stop() {
        channel.stop()
        logger.detachAppender(logs)
        logger.isAdditive = true
    }

    private fun rows(sql: String): List<String> =
        AdminTestDb.dataSource.connection.use { conn ->
            conn.createStatement().use { st ->
                st.executeQuery(sql).use { rs -> buildList { while (rs.next()) add(rs.getString(1)) } }
            }
        }

    private fun reports() = rows("SELECT source_id FROM bug_reports ORDER BY id")

    private fun followUps() = rows("SELECT source_message_id FROM bug_messages ORDER BY id")

    private fun sendVia(forum: BugForum, id: Long = POST): Boolean {
        channel.bind(forum)
        return channel.send(id.toString(), "Hi", 1)
    }

    @Test
    fun `without the bug tracker the bot asks for members only`() =
        assertEquals(setOf(GatewayIntent.GUILD_MEMBERS), botIntents(BugTrackerConfig()))

    @Test
    fun `with the bug tracker the bot also asks for messages`() =
        assertEquals(
            setOf(GatewayIntent.GUILD_MEMBERS, GatewayIntent.GUILD_MESSAGES, GatewayIntent.MESSAGE_CONTENT),
            botIntents(BugTrackerConfig(FORUM, "owner/repo", "tok-1")),
        )

    @Test
    fun `only a complete configuration builds the bug tracker`() {
        fun create(token: String, bugs: BugTrackerConfig) =
            DiscordRuntime.create(
                DiscordRuntimeConfig(token, GUILD, bugs),
                AdminTestDb.dataSource,
                SessionRepository(AdminTestDb.dataSource),
            ) { error("not needed") }

        val bugs = BugTrackerConfig(FORUM, "owner/repo", "tok-1")
        assertNull(create("bot-1", BugTrackerConfig()).bugRuntime)
        assertNull(create("", bugs).bugRuntime)
        assertNotNull(create("bot-1", bugs).bugRuntime)
    }

    @Test
    fun `a bug tracker that cannot be built leaves the bot without it`() {
        val runtimeLogger = LoggerFactory.getLogger(DiscordRuntime::class.java) as Logger
        val warnings = ListAppender<ILoggingEvent>().apply { start() }
        runtimeLogger.addAppender(warnings)
        try {
            val components =
                DiscordRuntime.create(
                    DiscordRuntimeConfig("bot-1", GUILD, BugTrackerConfig(FORUM, "owner/repo", "tok-1")),
                    AdminTestDb.dataSource,
                    SessionRepository(AdminTestDb.dataSource),
                    newBugService = { _, _, _ -> throw IllegalStateException("secret-detail") },
                ) { error("not needed") }

            assertNull(components.bugRuntime)
            assertEquals(setOf(GatewayIntent.GUILD_MEMBERS), components.botService.intents)
        } finally {
            runtimeLogger.detachAppender(warnings)
        }
        val warning = warnings.list.single()
        assertEquals(Level.WARN, warning.level)
        assertEquals("Bug tracker not started: IllegalStateException", warning.formattedMessage)
        assertNull(warning.throwableProxy)
    }

    @Test
    fun `only a complete model configuration gives a triager`() {
        assertNull(DiscordRuntime.createTriager(BugTrackerConfig(FORUM, "owner/repo", "tok-1")))
        assertNull(DiscordRuntime.createTriager(BugTrackerConfig(modelUrl = "http://127.0.0.1:1")))
        assertNotNull(DiscordRuntime.createTriager(BugTrackerConfig(modelUrl = "http://127.0.0.1:1", modelName = "m")))
    }

    @Test
    fun `the starter message becomes a report`() {
        channel.handle(message(10))

        assertEquals(
            listOf("discord|10|https://discord.com/channels/1/10|3|Reporter|Title 10|Text 10|1"),
            rows(
                "SELECT concat_ws('|', source, source_id, url, reporter_id, reporter_name, title, body, attachments)" +
                    " FROM bug_reports",
            ),
        )
        assertEquals(emptyList(), followUps())
    }

    @Test
    fun `a later message of the owner is a follow-up`() {
        channel.handle(message(10))
        channel.handle(message(10, 11))

        assertEquals(listOf("10"), reports())
        assertEquals(
            listOf("issue|11|Text 11|1"),
            rows("SELECT concat_ws('|', target, source_message_id, body, attachments) FROM bug_messages"),
        )
    }

    @Test
    fun `bots, other people, other channels and other guilds are ignored`() {
        channel.handle(message(10))

        channel.handle(message(20).copy(bot = true))
        channel.handle(message(20).copy(parentId = 99))
        channel.handle(message(20).copy(guildId = 99))
        channel.handle(message(10, 11).copy(bot = true))
        channel.handle(message(10, 12).copy(authorId = 99))
        channel.handle(message(10, 13).copy(parentId = 99))

        assertEquals(listOf("10"), reports())
        assertEquals(emptyList(), followUps())
    }

    @Test
    fun `send before the first catch-up fails`() {
        assertFailsWith<IllegalStateException> { channel.send("10", "Hi", 1) }
    }

    @Test
    fun `send reaches cached, active and archived posts`() {
        val post = FakePost(POST)

        assertTrue(sendVia(FakeForum(cached = listOf(post))))
        assertTrue(sendVia(FakeForum(active = listOf(post))))
        assertTrue(sendVia(FakeForum(archived = listOf(post))))

        assertEquals(listOf("Hi", "Hi", "Hi"), post.sent)
    }

    @Test
    fun `a post that Discord does not know or list is gone`() {
        val deleted = FakePost(POST, sendError = discordError(ErrorResponse.UNKNOWN_CHANNEL))

        assertFalse(sendVia(FakeForum(cached = listOf(deleted))))
        assertFalse(sendVia(FakeForum(archived = listOf(FakePost(snowflake(daysAgo(20)), daysAgo(10))))))
    }

    @Test
    fun `the search stops at posts archived before this one existed`() {
        val archived = listOf(5L, 29L, 31L, 40L).map { FakePost(snowflake(daysAgo(50)) + it, daysAgo(it)) }
        val forum = FakeForum(archived = archived)

        assertFalse(sendVia(forum))

        assertEquals(archived.take(3).map { it.id }, forum.walked)
    }

    @Test
    fun `a post unarchived during the search is still found`() {
        val post = FakePost(POST)
        lateinit var forum: FakeForum
        forum = FakeForum(onActive = { forum.unarchived = post })

        assertTrue(sendVia(forum))

        assertEquals(listOf("Hi"), post.sent)
    }

    @Test
    fun `anything else than a missing post throws`() {
        val noAccess = discordError(ErrorResponse.MISSING_ACCESS)

        assertFailsWith<ErrorResponseException> { sendVia(FakeForum(cached = listOf(FakePost(POST, sendError = noAccess)))) }
        assertFailsWith<ErrorResponseException> { sendVia(FakeForum(listingError = noAccess)) }
        assertFailsWith<ErrorResponseException> {
            sendVia(FakeForum(listingError = discordError(ErrorResponse.UNKNOWN_CHANNEL)))
        }
        assertFailsWith<BugForumUnavailable> { sendVia(FakeForum(cached = listOf(FakePost(POST)), connected = false)) }
    }

    @Test
    fun `catch-up reads active posts and those archived in the last week`() {
        val forum =
            FakeForum(
                active = listOf(FakePost(10, later = listOf(message(10, 11), message(10, 12)))),
                archived = listOf(FakePost(20, daysAgo(6)), FakePost(30, daysAgo(8)), FakePost(40, daysAgo(9))),
            )

        channel.readPosts(forum)
        channel.readPosts(forum)

        assertEquals(listOf("10", "20"), reports())
        assertEquals(listOf("11", "12"), followUps())
        assertFalse(40 in forum.walked)
    }

    @Test
    fun `a deleted starter message skips the submit only`() {
        channel.handle(message(10))

        channel.readPosts(
            FakeForum(
                active =
                    listOf(
                        FakePost(10, later = listOf(message(10, 11)), starterError = ErrorResponse.UNKNOWN_MESSAGE),
                        FakePost(20, later = listOf(message(20, 21)), starterError = ErrorResponse.UNKNOWN_MESSAGE),
                    ),
            ),
        )

        assertEquals(listOf("10"), reports())
        assertEquals(listOf("11"), followUps())
    }

    @Test
    fun `one failing post does not stop the rest and logs no text`() {
        channel.readPosts(FakeForum(active = listOf(FakePost(10, starterError = ErrorResponse.MISSING_ACCESS), FakePost(20))))

        assertEquals(listOf("20"), reports())
        val warning = logs.list.single { it.level == Level.WARN }
        assertTrue("10" in warning.formattedMessage && "MISSING_ACCESS" in warning.formattedMessage)
        assertNull(warning.throwableProxy)
    }

    @Test
    fun `a failing archive listing still reads the active posts`() {
        channel.readPosts(
            FakeForum(
                active = listOf(FakePost(10)),
                archived = listOf(FakePost(20)),
                archiveError = discordError(ErrorResponse.MISSING_ACCESS),
            ),
        )

        assertEquals(listOf("10", "20"), reports())
        assertTrue("MISSING_ACCESS" in logs.list.single { it.level == Level.WARN }.formattedMessage)
    }

    @Test
    fun `a failing active listing still reads the archived posts`() {
        channel.readPosts(
            FakeForum(archived = listOf(FakePost(20)), listingError = discordError(ErrorResponse.SERVER_ERROR)),
        )

        assertEquals(listOf("20"), reports())
        assertTrue("SERVER_ERROR" in logs.list.single { it.level == Level.WARN }.formattedMessage)
    }

    @Test
    fun `catch-up repeats, also after a failing run`() {
        val runs = CountDownLatch(4)
        val failures = ArrayDeque(listOf(IOException("text"), StackOverflowError("text")))
        val repeating = DiscordBugChannel(GUILD, FORUM, Duration.ofMillis(10)) { service }
        try {
            repeating.catchUp(
                FakeForum(
                    active = listOf(FakePost(10)),
                    onActive = {
                        runs.countDown()
                        failures.removeFirstOrNull()?.let { throw it }
                    },
                ),
            )

            assertTrue(runs.await(10, TimeUnit.SECONDS))
        } finally {
            repeating.stop()
        }
        assertEquals(listOf("10"), reports())
        assertFalse(logs.list.any { "text" in it.formattedMessage || it.throwableProxy != null })
    }

    @Test
    fun `stop waits for the running catch-up and later requests do nothing`() {
        val started = CountDownLatch(1)
        val finished = CountDownLatch(1)
        channel.catchUp(
            FakeForum(
                onActive = {
                    started.countDown()
                    try {
                        Thread.sleep(60_000)
                    } catch (e: InterruptedException) {
                        Thread.sleep(200)
                        finished.countDown()
                    }
                },
            ),
        )
        assertTrue(started.await(10, TimeUnit.SECONDS))

        channel.stop()

        assertEquals(0, finished.count)
        val late = FakeForum(archived = listOf(FakePost(20)))
        channel.catchUp(late)
        assertEquals(emptyList<Long>(), late.walked)
    }

    @Test
    fun `catch-ups never overlap and requests during one give one more`() {
        val running = AtomicInteger()
        val overlaps = AtomicInteger()
        val runs = AtomicInteger()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val twice = CountDownLatch(2)
        val forum =
            FakeForum(
                onActive = {
                    if (running.incrementAndGet() > 1) overlaps.incrementAndGet()
                    runs.incrementAndGet()
                    started.countDown()
                    release.await(10, TimeUnit.SECONDS)
                    running.decrementAndGet()
                    twice.countDown()
                },
            )

        channel.catchUp(forum)
        assertTrue(started.await(10, TimeUnit.SECONDS))
        repeat(3) { channel.catchUp(forum) }
        release.countDown()
        assertTrue(twice.await(10, TimeUnit.SECONDS))
        val last = CountDownLatch(1)
        channel.catchUp(FakeForum(onActive = last::countDown))
        assertTrue(last.await(10, TimeUnit.SECONDS))

        assertEquals(0, overlaps.get())
        assertEquals(2, runs.get())
    }
}
