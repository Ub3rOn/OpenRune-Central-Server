package dev.or2.central.bugs

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import dev.or2.central.admin.AdminTestDb
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.slf4j.LoggerFactory

class ForumBugsTest {
    private val server = LocalHttp()
    private val start = Instant.parse("2026-01-20T12:00:00Z")
    private var now = start
    private val clock =
        object : Clock() {
            override fun instant(): Instant = now

            override fun getZone(): ZoneId = ZoneOffset.UTC

            override fun withZone(zone: ZoneId): Clock = this
        }
    private val tracker = RecordingTracker()
    private val service: BugService =
        BugService(BugStore(AdminTestDb.dataSource), tracker, null, mapOf("forum" to lazyForum()), clock)
    private val forum = ForumBugs("${server.url}/board/", "test-secret", clock, Duration.ofSeconds(5)) { service }

    private val logger = LoggerFactory.getLogger(ForumBugs::class.java) as Logger
    private val logs = ListAppender<ILoggingEvent>()

    private fun lazyForum() =
        object : BugReplies {
            override fun send(sourceId: String, text: String, messageId: Int, closes: Boolean?) =
                forum.send(sourceId, text, messageId, closes)
        }

    @BeforeTest
    fun reset() {
        AdminTestDb.reset()
        logger.isAdditive = false
        logger.addAppender(logs.apply { start() })
    }

    @AfterTest
    fun stop() {
        logger.detachAppender(logs)
        logger.isAdditive = true
        server.close()
    }

    private fun post(id: Int, topic: Int = 7, first: Boolean = false, author: Int = 50, text: String = "Text $id") =
        """{"id":$id,"topic":$topic,"first":$first,"author":$author,"owner":50,"name":"Tester",""" +
            """"title":"Topic $topic","text":${JsonPrimitive(text)},"attachments":1}"""

    private fun page(vararg posts: String, more: Boolean = false) =
        Reply(200, """{"posts":[${posts.joinToString(",")}],"more":$more}""")

    private fun asked(): List<Long> =
        server.requests.filter { it.path.endsWith("/posts") }.map {
            Json.parseToJsonElement(it.body).jsonObject.getValue("after").jsonPrimitive.long
        }

    @Test
    fun `a topic becomes a bug and only the replies of its owner are added`() {
        server.respond = {
            if (it.path.endsWith("/reply")) Reply(200, """{"placed":true}""")
            else page(post(10, first = true), post(11, author = 51, text = "Me too"), post(12, text = "It is in Varrock"))
        }
        forum.poll()
        service.fileAndSend()

        val issue = tracker.issues.single()
        assertEquals("Topic 7", issue.title)
        assertEquals(setOf("needs triage", "source: forum"), issue.labels)
        assertTrue("${server.url}/board/viewtopic.php?t=7" in issue.body, issue.body)
        assertTrue("Text 10" in issue.body && "It is in Varrock" in issue.body, issue.body)
        assertFalse("Me too" in issue.body)
        assertTrue("Has 1 attachment, see the post." in issue.body)

        val reply = server.requests.last()
        assertEquals("/board/app.php/bugtracker/reply", reply.path)
        val sent = Json.parseToJsonElement(reply.body).jsonObject
        assertEquals(7, sent.getValue("topic").jsonPrimitive.long)
        assertEquals("Thanks! Noted as bug #1.", sent.getValue("text").jsonPrimitive.content)
    }

    @Test
    fun `requests are signed over the path, the time and the body`() {
        server.respond = { page() }
        forum.poll()

        val request = server.requests.single()
        val time = start.epochSecond.toString()
        assertEquals("POST", request.method)
        assertEquals("/board/app.php/bugtracker/posts", request.path)
        assertEquals("""{"after":0,"since":${start.minus(Duration.ofDays(14)).epochSecond}}""", request.body)
        assertEquals(time, request.header("X-Bugtracker-Timestamp"))
        assertEquals(
            ForumBugs.sign("test-secret", "/bugtracker/posts", time, request.body),
            request.header("X-Bugtracker-Signature"),
        )
        // The same example is checked by tools/bugtracker_check.php of the forum.
        assertEquals(
            "06cd69e946fb47a209da5544f30c3e4657c59befb423a9763ae652d4d99b66bf",
            ForumBugs.sign("test-secret-0123456789abcdef", "/bugtracker/posts", "1750000000", """{"after":5,"since":0}"""),
        )
    }

    @Test
    fun `reads on from the last post and looks back again every hour`() {
        server.respond = { if ("\"after\":0," in it.body) page(post(10, first = true)) else page() }
        repeat(2) { forum.poll() }
        now += Duration.ofMinutes(59)
        forum.poll()
        // Approved late, so its number is lower than what was read already.
        server.respond = { if ("\"after\":0," in it.body) page(post(5, topic = 6, first = true), post(10, first = true)) else page() }
        now += Duration.ofMinutes(1)
        repeat(2) { forum.poll() }

        assertEquals(listOf<Long>(0, 10, 10, 0, 10), asked())
        service.fileAndSend()
        assertEquals(setOf("Topic 6", "Topic 7"), tracker.issues.map { it.title }.toSet())
        assertEquals(2, tracker.issues.size)
    }

    @Test
    fun `reads all pages and stops when the forum repeats itself`() {
        server.respond = {
            when {
                "\"after\":0," in it.body -> page(post(10, first = true), more = true)
                "\"after\":10," in it.body -> page(post(11, topic = 8, first = true))
                else -> page()
            }
        }
        forum.poll()
        assertEquals(listOf<Long>(0, 10), asked())

        server.respond = { page(post(3, topic = 9, first = true), more = true) }
        forum.poll()
        assertEquals(listOf<Long>(0, 10, 11), asked())
    }

    @Test
    fun `a failing forum starts over and is logged once without its answer`() {
        server.respond = {
            if ("\"after\":0," in it.body) page(post(10, first = true), more = true) else Reply(500, "secret-detail")
        }
        repeat(2) { forum.poll() }
        server.respond = { Reply(200, """{"posts":"secret-detail"}""") }
        forum.poll()
        server.respond = { page() }
        forum.poll()

        assertEquals(listOf<Long>(0, 10, 0, 10, 0, 0), asked())
        assertEquals(
            listOf("Reading forum bugs failed: Forum returned HTTP 500", "Reading forum bugs works again"),
            logs.list.map { it.formattedMessage },
        )
    }

    @Test
    fun `a retried reply has the same key and a deleted topic drops it`() {
        server.respond = { Reply(500, "") }
        runCatching { forum.send("7", "Hi", 1) }.also { assertTrue(it.isFailure) }
        server.respond = { Reply(200, """{"placed":true}""") }
        assertTrue(forum.send("7", "Hi", 1))
        assertTrue(forum.send("7", "Hi", 2))
        server.respond = { Reply(200, """{"placed":false}""") }
        assertFalse(forum.send("8", "Hi", 1))

        val keys = server.requests.map { Json.parseToJsonElement(it.body).jsonObject.getValue("key").jsonPrimitive.content }
        assertEquals(keys[0], keys[1])
        assertNotEquals(keys[1], keys[2])
        assertNotEquals(keys[1], keys[3])
        assertTrue(keys.all { Regex("[0-9a-f]{64}").matches(it) })
    }

    @Test
    fun `a reply says whether the topic must be locked`() {
        server.respond = { Reply(200, """{"placed":true}""") }
        for (closes in listOf(null, true, false)) forum.send("7", "Hi", 1, closes)

        val locks = server.requests.map { Json.parseToJsonElement(it.body).jsonObject["lock"]?.jsonPrimitive?.content }
        assertEquals(listOf(null, "true", "false"), locks)
    }

    private class RecordingTracker : BugTracker {
        val issues = mutableListOf<BugIssue>()

        override fun findByMarker(marker: String): Int? = null

        override fun create(title: String, body: String, labels: Set<String>): Int {
            issues += BugIssue(issues.size + 1, title, body, labels, closed = false, stateReason = null)
            return issues.size
        }

        override fun get(number: Int) = issues[number - 1]

        override fun update(number: Int, title: String, body: String, labels: Set<String>) {
            issues[number - 1] = get(number).copy(title = title, body = body, labels = labels)
        }

        override fun comment(number: Int, text: String) = error("not needed")

        override fun open(limit: Int) = emptyList<BugIssue>()

        override fun changedSince(since: Instant) = emptyList<BugIssue>()
    }
}
