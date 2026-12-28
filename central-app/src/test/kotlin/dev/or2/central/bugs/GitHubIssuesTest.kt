package dev.or2.central.bugs

import java.time.Duration
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Test

class GitHubIssuesTest {
    private val server = LocalHttp()
    private val token = "test-token-123"
    private val github = GitHubIssues("owner/bugs", token, server.url)

    @AfterEach
    fun stop() = server.close()

    private fun issue(
        number: Int,
        body: String = "\"text\"",
        state: String = "open",
        reason: String = "null",
        extra: String = "",
    ) =
        """{"number":$number,"title":"Bug $number","body":$body,"state":"$state",""" +
            """"state_reason":$reason,"labels":[{"name":"game"},{"name":"needs triage"}]$extra}"""

    private fun pullRequest(number: Int, body: String = "\"text\"") =
        issue(number, body = body, extra = ""","pull_request":{"url":"x"}""")

    private fun list(vararg items: String) = items.joinToString(",", "[", "]")

    private fun json(text: String): JsonElement = Json.parseToJsonElement(text)

    @Test
    fun `every request is authenticated and versioned`() {
        server.respond = { request ->
            when {
                request.method == "POST" -> Reply(201, issue(5))
                request.method == "PATCH" -> Reply(200, issue(5))
                request.path.endsWith("/5") -> Reply(200, issue(5))
                else -> Reply(200, "[]")
            }
        }

        github.findByMarker("marker")
        github.create("t", "b", setOf("game"))
        github.get(5)
        github.update(5, "t", "b", setOf("game"))
        github.comment(5, "hello")
        github.open(10)
        github.changedSince(Instant.EPOCH)

        assertEquals(7, server.requests.size)
        server.requests.forEach {
            assertEquals("Bearer $token", it.header("Authorization"))
            assertEquals("application/vnd.github+json", it.header("Accept"))
            assertEquals("2022-11-28", it.header("X-GitHub-Api-Version"))
        }
    }

    @Test
    fun `create posts the issue and returns its number`() {
        server.respond = { Reply(201, issue(42)) }

        val number = github.create("Title \"x\"", "line\nbody", setOf("game", "source: discord"))

        assertEquals(42, number)
        val request = server.requests.single()
        assertEquals("POST", request.method)
        assertEquals("/repos/owner/bugs/issues", request.path)
        assertEquals(
            json(
                """{"title":"Title \"x\"","body":"line\nbody","labels":["game","source: discord"]}""",
            ),
            json(request.body),
        )
    }

    @Test
    fun `update replaces title, body and labels, and comment adds one`() {
        server.respond = { Reply(200, issue(7)) }

        github.update(7, "New", "Body", setOf("central"))
        github.comment(7, "A follow-up")

        val (update, comment) = server.requests
        assertEquals("PATCH", update.method)
        assertEquals("/repos/owner/bugs/issues/7", update.path)
        assertEquals(json("""{"title":"New","body":"Body","labels":["central"]}"""), json(update.body))
        assertEquals("POST", comment.method)
        assertEquals("/repos/owner/bugs/issues/7/comments", comment.path)
        assertEquals(json("""{"body":"A follow-up"}"""), json(comment.body))
    }

    @Test
    fun `get reads state, reason, labels and an empty body`() {
        server.respond = {
            Reply(200, issue(3, body = "null", state = "closed", reason = "\"not_planned\""))
        }

        val issue = github.get(3)

        assertEquals(
            BugIssue(3, "Bug 3", "", setOf("game", "needs triage"), true, "not_planned"),
            issue,
        )
    }

    @Test
    fun `open lists newest issues without pull requests, up to the limit`() {
        server.respond = { Reply(200, list(issue(9), pullRequest(8), issue(7), issue(6))) }

        val open = github.open(2)

        assertEquals(listOf(9, 7), open.map { it.number })
        assertNull(open.first().stateReason)
        assertFalse(open.first().closed)
        assertEquals(
            "state=open&sort=created&direction=desc&per_page=100",
            server.requests.single().query,
        )
    }

    @Test
    fun `open never returns more than 100`() {
        server.respond = { Reply(200, list(*Array(101) { issue(200 - it) })) }

        assertEquals(100, github.open(500).size)
    }

    @Test
    fun `marker is searched in open and closed issues, not in pull requests`() {
        val marker = BugIssueText.marker("discord", "1")
        val body = "\"$marker\\r\\n\\r\\nSummary\""
        val quoted = "\"text\\n$marker\""
        server.respond = {
            Reply(
                200,
                list(
                    pullRequest(9, body),
                    issue(8, body = "null"),
                    issue(7, body = quoted),
                    issue(6, body = body, state = "closed"),
                ),
            )
        }

        assertEquals(6, github.findByMarker(marker))
        assertNull(github.findByMarker(BugIssueText.marker("discord", "2")))
        assertEquals(
            "state=all&sort=created&direction=desc&per_page=100",
            server.requests.first().query,
        )
    }

    @Test
    fun `changedSince follows the next page`() {
        server.respond = { request ->
            if (request.query!!.endsWith("&page=1")) {
                val next = "<https://elsewhere.example/issues?page=2>; rel=\"next\""
                Reply(200, list(issue(2), pullRequest(3)), mapOf("Link" to next))
            } else {
                val previous = "<https://elsewhere.example/issues?page=1>; rel=\"prev\""
                Reply(200, list(issue(1, state = "closed")), mapOf("Link" to previous))
            }
        }

        val changed = github.changedSince(Instant.parse("2026-12-28T10:15:30Z"))

        assertEquals(listOf(2, 1), changed.map { it.number })
        assertEquals(
            listOf(1, 2).map { "state=all&since=2026-12-28T10:15:30Z&per_page=100&page=$it" },
            server.requests.map { it.query },
        )
    }

    @Test
    fun `an error status is reported without token or response body`() {
        server.respond = { Reply(401, """{"message":"Bad credentials: secret-detail"}""") }

        val error = assertFailsWith<BugTrackerException> { github.create("t", "report-text", setOf()) }

        val message = error.message!!
        assertTrue("401" in message, message)
        listOf(token, "secret-detail", "report-text").forEach { assertFalse(it in message, message) }
        assertNull(error.cause)
    }

    @Test
    fun `a malformed answer is a tracker error`() {
        val answers =
            listOf("", "<html>secret-detail</html>", "[]", "{}", """{"number":"secret-detail"}""")
        for (answer in answers) {
            server.respond = { Reply(200, answer) }

            val error = assertFailsWith<BugTrackerException>(answer) { github.get(1) }

            assertFalse("secret-detail" in error.message!!, error.message)
            assertNull(error.cause)
        }
        server.respond = { Reply(200, "{}") }
        assertFailsWith<BugTrackerException> { github.open(5) }
    }

    @Test
    fun `an unreachable server is a tracker error`() {
        server.close()

        assertFailsWith<BugTrackerException> { github.get(1) }
    }

    @Test
    fun `a token that cannot be sent does not show up in the error`() {
        val broken = GitHubIssues("owner/bugs", "bad\ntoken-value", server.url)

        val error = assertFailsWith<BugTrackerException> { broken.get(1) }

        assertFalse("token-value" in error.message!!, error.message)
    }

    @Test
    fun `a stalled response body is a tracker error`() {
        server.respond = { Reply(200, "{\"number\":", stall = true) }
        val impatient = GitHubIssues("owner/bugs", token, server.url, Duration.ofMillis(500))

        assertTimeoutPreemptively(Duration.ofSeconds(5)) {
            assertFailsWith<BugTrackerException> { impatient.get(1) }
        }
        assertEquals(1, server.requests.size)
    }

    @Test
    fun `an interrupted call keeps the interrupt flag`() {
        server.respond = { Reply(200, issue(1)) }
        Thread.currentThread().interrupt()

        assertFailsWith<BugTrackerException> { github.get(1) }

        assertTrue(Thread.interrupted())
    }
}
