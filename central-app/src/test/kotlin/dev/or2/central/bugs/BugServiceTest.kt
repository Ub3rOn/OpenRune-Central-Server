package dev.or2.central.bugs

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import dev.or2.central.admin.AdminTestDb
import java.sql.Connection
import java.sql.SQLException
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.sql.DataSource
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.slf4j.LoggerFactory

private const val PLACE_QUESTION =
    "Where exactly does it happen? For example the place in the game or the page on the website."
private const val QUESTION =
    "Does this happen in the game, on the website or in the launcher, and what exactly goes wrong?"

class BugServiceTest {
    private val clock = FakeClock()
    private val tracker = FakeTracker(clock)
    private val triager = FakeTriager()
    private val replies = FakeReplies()
    private val service = newService()

    private val logger = LoggerFactory.getLogger(BugService::class.java) as Logger

    @BeforeTest
    fun reset() {
        AdminTestDb.reset()
        logger.level = Level.OFF
    }

    @AfterTest
    fun restore() {
        logger.level = null
        Thread.interrupted()
    }

    @Test
    fun `same post twice gives one issue`() {
        service.submit(report("1"))
        service.submit(report("1", title = "Edited"))
        service.fileAndSend()
        service.submit(report("1"))
        service.fileAndSend()

        assertEquals(listOf("Title 1"), tracker.created.map { it.title })
        assertEquals(setOf("needs triage", "source: discord"), tracker.created.single().labels)
        assertEquals(BugIssueText.body(report("1"), null), tracker.created.single().body)
        assertEquals(listOf("1" to "Thanks! Noted as bug #1."), replies.sent)
    }

    @Test
    fun `lost answer from GitHub gives one issue`() {
        tracker.afterCreate = { throw BugTrackerException("GitHub request failed") }
        service.submit(report("1"))
        service.fileAndSend()
        assertEquals(emptyList(), replies.sent)

        tracker.afterCreate = {}
        clock.advance(minutes = 1)
        service.fileAndSend()

        assertEquals(1, tracker.created.size)
        assertEquals(listOf("1" to "Thanks! Noted as bug #1."), replies.sent)
    }

    @Test
    fun `a crash right after creating the issue does not give a second one`() {
        tracker.afterCreate = { throw StackOverflowError() }
        service.submit(report("1"))
        runCatching { service.fileAndSend() }

        tracker.afterCreate = {}
        clock.advance(minutes = 1)
        newService().fileAndSend()

        assertEquals(1, tracker.created.size)
        assertEquals(1, replies.sent.size)
    }

    @Test
    fun `an issue closed before it was linked is still announced`() {
        service.pollIssues()
        tracker.afterCreate = { throw BugTrackerException("GitHub request failed") }
        service.submit(report("1"))
        service.fileAndSend()
        tracker.close(1, "completed")
        clock.advance(minutes = 10)
        service.pollIssues()

        clock.advance(minutes = 10)
        service.fileAndSend()
        service.pollIssues()
        service.fileAndSend()

        assertEquals(
            listOf("Thanks! Noted as bug #1.", "Bug #1 is fixed. Thanks for reporting! Still happening? Please make a new post."),
            replies.texts(),
        )
    }

    @Test
    fun `failing GitHub keeps the report and files it later`() {
        tracker.failures = 2
        service.submit(report("1"))
        service.fileAndSend()
        clock.advance(minutes = 1)
        service.fileAndSend()
        assertEquals(0, tracker.failures)

        clock.advance(minutes = 1)
        service.fileAndSend()
        assertEquals(0, tracker.created.size)

        clock.advance(minutes = 1)
        service.fileAndSend()
        assertEquals(1, tracker.created.size)
    }

    @Test
    fun `failed GitHub call ends the round and delays only that report`() {
        tracker.failures = 1
        service.submit(report("1"))
        service.submit(report("2"))
        service.fileAndSend()
        assertEquals(0, tracker.created.size)

        service.fileAndSend()
        assertEquals(listOf("Title 2"), tracker.created.map { it.title })

        clock.advance(minutes = 1)
        service.fileAndSend()
        assertEquals(listOf("Title 2", "Title 1"), tracker.created.map { it.title })
    }

    @Test
    fun `waiting time doubles up to an hour`() {
        service.submit(report("1"))
        for (minutes in listOf(1L, 2, 4, 8, 16, 32, 60, 60)) {
            tracker.failures = 1
            service.fileAndSend()
            assertEquals(0, tracker.failures)
            tracker.failures = 1
            clock.advance(minutes = minutes, seconds = -1)
            service.fileAndSend()
            assertEquals(1, tracker.failures, "tried again before $minutes minutes")
            clock.advance(seconds = 1)
        }
        tracker.failures = 0
        service.fileAndSend()
        assertEquals(1, tracker.created.size)
    }

    @Test
    fun `unexpected failure of one report does not stop the others`() {
        tracker.beforeCreate = { if (it == "Title 1") error("boom") }
        service.submit(report("1"))
        service.submit(report("2"))
        service.fileAndSend()

        assertEquals(listOf("Title 2"), tracker.created.map { it.title })
        assertEquals(listOf("Thanks! Noted as bug #1."), replies.texts())
    }

    @Test
    fun `report above the hourly limit waits`() {
        repeat(21) { service.submit(report("a$it")) }
        service.submit(report("b", reporterId = "other"))
        service.fileAndSend()
        assertEquals((List(20) { "a$it" } + "b").map { "Title $it" }, tracker.created.map { it.title })

        clock.advance(minutes = 59)
        service.fileAndSend()
        assertEquals(21, tracker.created.size)

        clock.advance(minutes = 1)
        service.fileAndSend()
        assertEquals("Title a20", tracker.created.last().title)
        assertEquals(22, tracker.created.size)
    }

    @Test
    fun `triage sets title, labels and summary`() {
        file("1")
        file("2")
        tracker.label(2, "in progress")
        val triage = Triage(BugPart.GAME, BugSeverity.HIGH, "Banker is silent", "He says nothing.", listOf(1))
        triager.answer = { if (it == "Title 2") triage else gameTriage() }
        service.triagePending()

        val issue = tracker.get(2)
        assertEquals("Banker is silent", issue.title)
        assertEquals(setOf("source: discord", "in progress", "game", "severity: high"), issue.labels)
        assertEquals(BugIssueText.body(report("2"), triage), issue.body)
        assertEquals(listOf(listOf(2), listOf(1)), triager.offered)

        service.triagePending()
        assertEquals(2, triager.texts.size)
    }

    @Test
    fun `Qwen offline leaves needs triage and retries`() {
        file("1")
        file("2")
        triager.answer = { throw TriagerUnavailable("Model request failed") }
        service.triagePending()
        assertEquals(1, triager.texts.size)
        assertTrue("needs triage" in tracker.get(1).labels)

        triager.answer = { gameTriage() }
        service.triagePending()
        assertTrue("needs triage" in tracker.get(1).labels)
        assertTrue("game" in tracker.get(2).labels)

        clock.advance(minutes = 1)
        service.triagePending()
        assertTrue("game" in tracker.get(1).labels)
    }

    @Test
    fun `three invalid answers become unknown`() {
        file("1")
        triager.answer = { throw InvalidTriage("Unknown part") }
        service.triagePending()
        clock.advance(minutes = 1)
        newService().triagePending()
        assertEquals(setOf("needs triage", "source: discord"), tracker.get(1).labels)

        clock.advance(minutes = 2)
        service.triagePending()
        assertEquals("Title 1", tracker.get(1).title)
        assertEquals(setOf("unknown", "severity: normal", "needs info", "source: discord"), tracker.get(1).labels)

        clock.advance(minutes = 60)
        service.triagePending()
        assertEquals(3, triager.texts.size)
        service.fileAndSend()
        assertEquals(QUESTION, replies.texts().last())
    }

    @Test
    fun `GitHub failing after the third invalid answer does not ask the model again`() {
        file("1")
        triager.answer = { throw InvalidTriage("Unknown part") }
        service.triagePending()
        clock.advance(minutes = 1)
        service.triagePending()
        clock.advance(minutes = 2)
        triager.answer = {
            tracker.failures = 1
            throw InvalidTriage("Unknown part")
        }
        service.triagePending()
        assertTrue("needs triage" in tracker.get(1).labels)

        clock.advance(minutes = 4)
        service.triagePending()
        assertEquals(3, triager.texts.size)
        assertTrue("unknown" in tracker.get(1).labels)
    }

    @Test
    fun `owner removed needs triage, nothing changes`() {
        file("1")
        tracker.edit(1) { it.copy(labels = setOf("website")) }
        val before = tracker.get(1)
        service.triagePending()
        assertEquals(before, tracker.get(1))
        assertEquals(0, triager.texts.size)

        tracker.label(1, "needs triage")
        service.triagePending()
        assertEquals(0, triager.texts.size)
    }

    @Test
    fun `owner removed needs triage during the Qwen call, nothing changes`() {
        file("1")
        triager.answer = {
            tracker.edit(1) { it.copy(labels = setOf("website")) }
            gameTriage()
        }
        service.triagePending()
        assertEquals("Title 1", tracker.get(1).title)
        assertEquals(setOf("website"), tracker.get(1).labels)
    }

    @Test
    fun `owner closed the issue during the Qwen call, nothing changes`() {
        file("1")
        triager.answer = {
            tracker.close(1, "not_planned")
            gameTriage().copy(part = BugPart.UNKNOWN)
        }
        service.triagePending()
        clock.advance(minutes = 60)
        service.triagePending()
        service.fileAndSend()

        assertEquals("Title 1", tracker.get(1).title)
        assertEquals(setOf("needs triage", "source: discord"), tracker.get(1).labels)
        assertEquals(1, triager.texts.size)
        assertEquals(listOf("Thanks! Noted as bug #1."), replies.texts())
    }

    @Test
    fun `unknown asks for the part, then the place, and each answer triages again`() {
        file("1")
        triager.answer = { gameTriage().copy(part = BugPart.UNKNOWN) }
        service.triagePending()
        service.fileAndSend()
        assertEquals(QUESTION, replies.texts().last())
        assertTrue("unknown" in tracker.get(1).labels)

        followUp("m1", "On the website")
        newService().triagePending()
        assertEquals(listOf("Body 1", "Body 1\n\nOn the website"), triager.texts)

        followUp("m2", "Really")
        newService().triagePending()
        service.fileAndSend()
        assertEquals(3, triager.texts.size)
        assertEquals(
            listOf(
                "Thanks! Noted as bug #1.",
                QUESTION,
                "Thanks, noted! I added it to bug #1.\n$PLACE_QUESTION",
                "Thanks, noted! I added it to bug #1.",
            ),
            replies.texts(),
        )

        followUp("m3", "Anyone?")
        service.triagePending()
        assertEquals(3, triager.texts.size)
    }

    @Test
    fun `a known part with gaps asks at most three different questions`() {
        file("1")
        triager.answer = { gameTriage().copy(missing = BugQuestion.entries.reversed()) }
        repeat(5) {
            service.triagePending()
            service.fileAndSend()
            followUp("m$it", "Answer $it")
        }

        val noted = "Thanks, noted! Bug #1 is now filed under: game."
        assertEquals(
            listOf(
                "Thanks! Noted as bug #1.",
                BugQuestion.RESULT.text,
                "$noted\n${BugQuestion.STEPS.text}",
                "$noted\n${BugQuestion.PLACE.text}",
                noted,
            ),
            replies.texts(),
        )
        assertEquals(4, triager.texts.size)
        assertEquals(setOf("game", "severity: normal", "source: discord"), tracker.get(1).labels)
    }

    @Test
    fun `needs info stays on while the bot waits for the reporter`() {
        file("1")
        triager.answer = { gameTriage().copy(missing = listOf(BugQuestion.STEPS)) }
        service.triagePending()
        assertTrue("needs info" in tracker.get(1).labels)

        tracker.edit(1) { it.copy(labels = setOf("website")) }
        followUp("m1", "I clicked it")
        service.triagePending()
        assertEquals(1, triager.texts.size)
        assertEquals(setOf("website"), tracker.get(1).labels)
    }

    @Test
    fun `an answer that settles the part is confirmed once with that part`() {
        file("1")
        triager.answer = { gameTriage().copy(part = BugPart.UNKNOWN) }
        service.triagePending()
        followUp("m1", "On the website")
        triager.answer = { throw TriagerUnavailable("Model request failed") }
        service.triagePending()
        service.fileAndSend()
        assertEquals(QUESTION, replies.texts().last())

        triager.answer = { gameTriage().copy(part = BugPart.WEBSITE) }
        clock.advance(minutes = 1)
        service.triagePending()
        followUp("m2", "Really")
        service.triagePending()
        service.fileAndSend()

        assertTrue("website" in tracker.get(1).labels)
        assertEquals(
            listOf("Thanks! Noted as bug #1.", QUESTION, "Thanks, noted! Bug #1 is now filed under: website."),
            replies.texts(),
        )
    }

    @Test
    fun `an answer on a closed issue is not confirmed`() {
        file("1")
        triager.answer = { gameTriage().copy(part = BugPart.UNKNOWN) }
        service.triagePending()
        tracker.close(1, "not_planned")
        followUp("m1", "On the website")
        service.triagePending()
        service.fileAndSend()
        assertEquals(QUESTION, replies.texts().last())
    }

    @Test
    fun `three invalid answers after the reporter's answer keep the first triage`() {
        file("1")
        triager.answer = { gameTriage().copy(part = BugPart.UNKNOWN, severity = BugSeverity.HIGH) }
        service.triagePending()
        val before = tracker.get(1)
        followUp("m1", "On the website")
        triager.answer = { throw InvalidTriage("Unknown part") }
        repeat(4) {
            service.triagePending()
            clock.advance(minutes = 60)
        }
        service.fileAndSend()

        assertEquals("Better title", before.title)
        assertEquals(before, tracker.get(1).copy(body = before.body))
        assertTrue(tracker.get(1).body.startsWith(before.body))
        assertEquals(listOf("On the website"), additions(1))
        assertEquals(4, triager.texts.size)
        assertEquals(1, replies.texts().count { it == QUESTION })
        assertEquals("Thanks, noted! I added it to bug #1.", replies.texts().last())
    }

    @Test
    fun `answer is not triaged when the owner already chose a part`() {
        file("1")
        triager.answer = { gameTriage().copy(part = BugPart.UNKNOWN) }
        service.triagePending()
        tracker.edit(1) { it.copy(labels = setOf("launcher")) }
        followUp("m1", "On the website")
        service.triagePending()
        service.fileAndSend()

        assertEquals(1, triager.texts.size)
        assertEquals(setOf("launcher"), tracker.get(1).labels)
        assertEquals("Thanks, noted! I added it to bug #1.", replies.texts().last())
    }

    @Test
    fun `without a triager bugs are still filed`() {
        val service = newService(triager = null)
        service.submit(report("1"))
        service.fileAndSend()
        service.triagePending()
        assertEquals(setOf("needs triage", "source: discord"), tracker.get(1).labels)

        this.service.triagePending()
        assertTrue("game" in tracker.get(1).labels)
    }

    @Test
    fun `each state gives its exact text once, also with a new BugService on the same database`() {
        file("1")
        replies.sent.clear()
        fun poll(): List<String> {
            clock.advance(minutes = 2)
            service.pollIssues()
            service.pollIssues()
            service.fileAndSend()
            newService().apply {
                pollIssues()
                fileAndSend()
            }
            return replies.texts().also { replies.sent.clear() }
        }
        val reopened = listOf("Bug #1 has been reopened.")
        val duplicate = listOf("Bug #1 was already reported and is being tracked.")
        val closed = listOf("Bug #1 was reviewed and closed.")

        assertEquals(emptyList(), poll())
        tracker.close(1, "completed")
        assertEquals(listOf("Bug #1 is fixed. Thanks for reporting! Still happening? Please make a new post."), poll())
        tracker.reopen(1)
        assertEquals(reopened, poll())
        tracker.close(1, "not_planned")
        assertEquals(closed, poll())
        tracker.reopen(1)
        assertEquals(reopened, poll())
        tracker.close(1, null)
        assertEquals(closed, poll())
        tracker.reopen(1)
        assertEquals(reopened, poll())
        tracker.close(1, "duplicate")
        assertEquals(duplicate, poll())
        tracker.reopen(1)
        assertEquals(reopened, poll())
        tracker.label(1, "duplicate")
        assertEquals(emptyList(), poll())
        tracker.close(1, "completed")
        assertEquals(duplicate, poll())
    }

    @Test
    fun `only closing and reopening change the post`() {
        file("1")
        tracker.close(1, "completed")
        service.pollIssues()
        service.fileAndSend()
        tracker.reopen(1)
        clock.advance(minutes = 1)
        service.pollIssues()
        service.fileAndSend()
        assertEquals(listOf(null, true, false), replies.closes)
    }

    @Test
    fun `polling looks back 30 days first and then to the last successful poll`() {
        val start = clock.instant()
        clock.advance(millis = 700)
        service.pollIssues()
        clock.advance(minutes = 2)
        tracker.failures = 1
        service.pollIssues()
        clock.advance(minutes = 2)
        tracker.beforePoll = { clock.advance(minutes = 1) }
        service.pollIssues()
        service.pollIssues()

        assertEquals(
            listOf(
                start.minus(Duration.ofDays(30)),
                start.minus(Duration.ofMinutes(5)),
                start.minus(Duration.ofMinutes(5)),
                start.minus(Duration.ofMinutes(1)),
            ),
            tracker.polledSince,
        )
    }

    @Test
    fun `failed first poll still looks back 30 days`() {
        tracker.failures = 1
        service.pollIssues()
        service.pollIssues()
        assertEquals(List(2) { clock.instant().minus(Duration.ofDays(30)) }, tracker.polledSince)
    }

    @Test
    fun `follow-up of the reporter is added to the issue once, others are ignored`() {
        service.submit(report("1"))
        followUp("m1", "It is `broken`", attachments = 2)
        followUp("m1", "It is `broken`", attachments = 2)
        followUp("m2", "Me too", authorId = "other")
        followUp("m3", "Lost", sourceId = "unknown post")
        service.fileAndSend()
        service.fileAndSend()

        assertEquals(listOf("It is `broken`"), additions(1))
        assertTrue(tracker.get(1).body.endsWith(BugIssueText.comment("It is `broken`", 2)))
        assertEquals(emptyList(), tracker.comments)
    }

    @Test
    fun `follow-ups wait until the issue exists`() {
        tracker.failures = 1
        service.submit(report("1"))
        followUp("m1", "More")
        service.fileAndSend()
        assertEquals(emptyList(), tracker.created)
        assertEquals(0, tracker.failures)

        clock.advance(minutes = 1)
        service.fileAndSend()
        assertEquals(listOf("More"), additions(1))
    }

    @Test
    fun `twenty-first follow-up is ignored`() {
        file("1")
        repeat(21) { followUp("m$it", "Message $it") }
        service.fileAndSend()
        assertEquals((0..19).map { "Message $it" }, additions(1))
    }

    @Test
    fun `concurrent follow-ups stay within the limit`() {
        file("1")
        val pool = Executors.newFixedThreadPool(8)
        repeat(40) { pool.execute { followUp("m$it", "Message $it") } }
        pool.shutdown()
        assertTrue(pool.awaitTermination(60, TimeUnit.SECONDS))
        service.fileAndSend()
        assertEquals(20, additions(1).size)
    }

    @Test
    fun `failed addition keeps the order of its report and does not stop others`() {
        file("1")
        file("2")
        followUp("m1", "First")
        followUp("m2", "Second")
        followUp("m3", "Elsewhere", sourceId = "2")
        tracker.failures = 1
        service.fileAndSend()
        assertEquals(listOf("Elsewhere"), additions(2))
        assertEquals(emptyList(), additions(1))

        clock.advance(minutes = 1)
        service.fileAndSend()
        assertEquals(listOf("First", "Second"), additions(1))
    }

    @Test
    fun `an answer is worked into the issue and is there once`() {
        file("1")
        triager.answer = { gameTriage().copy(missing = listOf(BugQuestion.STEPS)) }
        service.triagePending()
        followUp("m1", "I clicked it")
        triager.answer = { gameTriage().copy(summary = "The whole story") }
        service.triagePending()
        service.fileAndSend()

        assertTrue("The whole story" in tracker.get(1).body)
        assertTrue("Body 1" in tracker.get(1).body)
        assertEquals(listOf("I clicked it"), additions(1))
        assertEquals(emptyList(), tracker.comments)
    }

    @Test
    fun `follow-up sent during the Qwen call is not lost`() {
        file("1")
        triager.answer = {
            followUp("m1", "One more thing")
            service.fileAndSend()
            gameTriage()
        }
        service.triagePending()
        assertEquals(listOf("One more thing"), additions(1))
    }

    @Test
    fun `a new triage keeps the notes of the owner`() {
        file("1")
        triager.answer = { gameTriage().copy(missing = listOf(BugQuestion.STEPS), duplicates = listOf(9)) }
        service.triagePending()
        tracker.edit(1) { it.copy(body = it.body.replace("\n", "\r\n") + "\r\n\r\nMy note") }
        followUp("m1", "I clicked it")
        service.fileAndSend()
        triager.answer = { gameTriage().copy(summary = "The whole story") }
        service.triagePending()

        assertEquals(
            """
            <!-- bug-source: discord:1 -->

            **Summary (Qwen):** The whole story
            **Reporter:** Name · https://discord.invalid/1

            **Original report:**
            ```
            Body 1
            ```

            My note

            **Added by the reporter:** <!-- follow-up 3 -->
            ```
            I clicked it
            ```
            """.trimIndent(),
            tracker.get(1).body,
        )
    }

    @Test
    fun `follow-up keeps what the owner wrote and chose`() {
        file("1")
        tracker.edit(1) { it.copy(title = "Mine", body = it.body + "\r\nMy note", labels = setOf("website")) }
        followUp("m1", "More")
        service.fileAndSend()

        val issue = tracker.get(1)
        assertEquals("Mine", issue.title)
        assertEquals(setOf("website"), issue.labels)
        assertTrue("\r\nMy note\n\n" in issue.body)
        assertEquals(listOf("More"), additions(1))
    }

    @Test
    fun `follow-up on a closed issue or a full one becomes a comment`() {
        file("1")
        file("2")
        tracker.close(1, "completed")
        tracker.edit(2) { it.copy(body = it.body + "x".repeat(60_000)) }
        followUp("m1", "Still broken")
        followUp("m2", "More", sourceId = "2")
        service.fileAndSend()
        assertEquals(
            listOf(1 to BugIssueText.comment("Still broken", 0), 2 to BugIssueText.comment("More", 0)),
            tracker.comments,
        )
    }

    @Test
    fun `deleted post drops the reply and the next one still goes out`() {
        replies.deleted += "1"
        service.submit(report("1"))
        service.submit(report("2"))
        service.fileAndSend()
        assertEquals(listOf("2" to "Thanks! Noted as bug #2."), replies.sent)

        replies.deleted.clear()
        clock.advance(minutes = 60)
        service.fileAndSend()
        assertEquals(1, replies.sent.size)
    }

    @Test
    fun `reply is given up after two hundred failed attempts`() {
        replies.failing += "1"
        service.submit(report("1"))
        service.submit(report("2"))
        repeat(200) {
            service.fileAndSend()
            clock.advance(minutes = 60)
        }
        assertEquals(200, replies.attempts.count { it == "1" })
        assertEquals(listOf("2"), replies.sent.map { it.first })

        replies.failing.clear()
        service.fileAndSend()
        assertEquals(1, replies.sent.size)
    }

    @Test
    fun `replies keep their order per report`() {
        file("1")
        file("2")
        replies.sent.clear()
        replies.failing += "1"
        tracker.close(1, "completed")
        service.pollIssues()
        service.fileAndSend()
        tracker.reopen(1)
        tracker.close(2, "completed")
        service.pollIssues()
        replies.failing.clear()
        service.fileAndSend()
        assertEquals(listOf("2" to "Bug #2 is fixed. Thanks for reporting! Still happening? Please make a new post."), replies.sent)

        clock.advance(minutes = 1)
        service.fileAndSend()
        assertEquals(
            listOf("Bug #1 is fixed. Thanks for reporting! Still happening? Please make a new post.", "Bug #1 has been reopened."),
            replies.texts().drop(1),
        )
    }

    @Test
    fun `given up reply does not block the next one`() {
        replies.failing += "1"
        service.submit(report("1"))
        repeat(200) {
            service.fileAndSend()
            clock.advance(minutes = 60)
        }
        replies.failing.clear()
        tracker.close(1, "completed")
        service.pollIssues()
        service.fileAndSend()
        assertEquals(listOf("Bug #1 is fixed. Thanks for reporting! Still happening? Please make a new post."), replies.texts())
    }

    @Test
    fun `addition is given up after two hundred failed attempts and then frees the next one`() {
        file("1")
        followUp("m1", "First")
        followUp("m2", "Second")
        repeat(199) {
            tracker.failures = 1
            service.fileAndSend()
            assertEquals(0, tracker.failures, "attempt ${it + 1}")
            clock.advance(minutes = 60)
        }
        assertEquals(emptyList(), additions(1))

        tracker.failures = 1
        service.fileAndSend()
        assertEquals(listOf("Second"), additions(1))
        clock.advance(minutes = 60)
        service.fileAndSend()
        assertEquals(listOf("Second"), additions(1))
    }

    @Test
    fun `NUL characters do not lose a report or follow-up`() {
        val nul = "\u0000"
        service.submit(
            BugReport("discord$nul", "1$nul", "url$nul", "reporter$nul", "Na${nul}me", "Ti${nul}tle", "Bo${nul}dy", 0),
        )
        service.followUp("discord$nul", "1$nul", "reporter$nul", "m1$nul", "Mo${nul}re", 0)
        service.fileAndSend()

        val stored = BugReport("discord", "1", "url", "reporter", "Name", "Title", "Body", 0)
        assertEquals("Title", tracker.created.single().title)
        assertEquals(BugIssueText.body(stored, null), tracker.created.single().body)
        assertEquals(listOf("More"), additions(1))
    }

    @Test
    fun `source without replies is retried`() {
        val service = BugService(BugStore(AdminTestDb.dataSource), tracker, triager, emptyMap(), clock)
        service.submit(report("1"))
        service.fileAndSend()
        clock.advance(minutes = 1)
        this.service.fileAndSend()
        assertEquals(1, replies.sent.size)
    }

    @Test
    fun `interrupt stops the work and stays visible`() {
        replies.onSend = { throw InterruptedException() }
        service.submit(report("1"))
        service.submit(report("2"))
        service.fileAndSend()

        assertTrue(Thread.interrupted())
        assertEquals(listOf("1"), replies.attempts)
    }

    @Test
    fun `logs name the report and the failure but never its text`() {
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        logger.level = Level.INFO
        logger.addAppender(appender)
        try {
            tracker.failures = 1
            service.submit(report("1", title = "Secret"))
            service.fileAndSend()
            tracker.beforeCreate = { error("quotes $it") }
            service.submit(report("2", title = "Secret"))
            service.fileAndSend()
            val brokenDatabase =
                object : DataSource by AdminTestDb.dataSource {
                    override fun getConnection(): Connection = throw SQLException("quotes Secret")
                }
            BugService(BugStore(brokenDatabase), tracker, triager, emptyMap(), clock)
                .submit(report("3", title = "Secret"))
        } finally {
            logger.detachAppender(appender)
        }

        assertEquals(
            listOf(
                "Filing of bug report 1 failed: BugTrackerException: GitHub returned HTTP 401",
                "Filing of bug report 2 failed: IllegalStateException",
                "Storing bug report of discord post 3 failed: SQLException",
            ),
            appender.list.map { it.formattedMessage },
        )
        assertTrue(appender.list.all { it.throwableProxy == null })
    }

    private fun newService(triager: BugTriager? = this.triager) =
        BugService(BugStore(AdminTestDb.dataSource), tracker, triager, mapOf("discord" to replies), clock)

    private fun additions(number: Int): List<String> =
        Regex("\\*\\*Added by the reporter:\\*\\* <!-- follow-up \\d+ -->\n`+\n(.*?)\n`+(?:\n|$)", RegexOption.DOT_MATCHES_ALL)
            .findAll(tracker.get(number).body)
            .map { it.groupValues[1] }
            .toList()

    private fun file(sourceId: String) {
        service.submit(report(sourceId))
        service.fileAndSend()
    }

    private fun followUp(
        messageId: String,
        text: String,
        authorId: String = "reporter",
        sourceId: String = "1",
        attachments: Int = 0,
    ) = service.followUp("discord", sourceId, authorId, messageId, text, attachments)

    private fun report(sourceId: String, reporterId: String = "reporter", title: String = "Title $sourceId") =
        BugReport(
            source = "discord",
            sourceId = sourceId,
            url = "https://discord.invalid/$sourceId",
            reporterId = reporterId,
            reporterName = "Name",
            title = title,
            body = "Body $sourceId",
            attachments = 0,
        )

    private fun gameTriage() = Triage(BugPart.GAME, BugSeverity.NORMAL, "Better title", "Summary", emptyList())

    private class FakeClock : Clock() {
        private var now = Instant.parse("2026-01-01T12:00:00Z")

        override fun instant(): Instant = now

        override fun getZone(): ZoneId = ZoneOffset.UTC

        override fun withZone(zone: ZoneId): Clock = this

        fun advance(minutes: Long = 0, seconds: Long = 0, millis: Long = 0) {
            now = now.plusSeconds(minutes * 60 + seconds).plusMillis(millis)
        }
    }

    private class FakeTracker(private val clock: Clock) : BugTracker {
        val created = mutableListOf<BugIssue>()
        val comments = mutableListOf<Pair<Int, String>>()
        val polledSince = mutableListOf<Instant>()
        var failures = 0
        var beforeCreate: (String) -> Unit = {}
        var afterCreate: () -> Unit = {}
        var beforePoll: () -> Unit = {}
        private val issues = sortedMapOf<Int, BugIssue>()
        private val changed = mutableMapOf<Int, Instant>()

        override fun findByMarker(marker: String): Int? {
            failIfAsked()
            return issues.values.find { BugIssueText.hasMarker(it.body, marker) }?.number
        }

        override fun create(title: String, body: String, labels: Set<String>): Int {
            failIfAsked()
            beforeCreate(title)
            val issue = BugIssue(issues.size + 1, title, body, labels, closed = false, stateReason = null)
            created += issue
            edit(issue.number, issue)
            afterCreate()
            return issue.number
        }

        override fun get(number: Int): BugIssue {
            failIfAsked()
            return issues.getValue(number)
        }

        override fun update(number: Int, title: String, body: String, labels: Set<String>) {
            failIfAsked()
            edit(number) { it.copy(title = title, body = body, labels = labels) }
        }

        override fun comment(number: Int, text: String) {
            failIfAsked()
            comments += number to text
        }

        override fun open(limit: Int): List<BugIssue> {
            failIfAsked()
            return issues.values.filterNot { it.closed }.reversed().take(limit)
        }

        override fun changedSince(since: Instant): List<BugIssue> {
            polledSince += since
            beforePoll()
            failIfAsked()
            return issues.values.filter { changed.getValue(it.number) >= since }
        }

        fun edit(number: Int, change: (BugIssue) -> BugIssue) = edit(number, change(issues.getValue(number)))

        fun label(number: Int, label: String) = edit(number) { it.copy(labels = it.labels + label) }

        fun close(number: Int, reason: String?) = edit(number) { it.copy(closed = true, stateReason = reason) }

        fun reopen(number: Int) = edit(number) { it.copy(closed = false, stateReason = "reopened") }

        private fun edit(number: Int, issue: BugIssue) {
            issues[number] = issue
            changed[number] = clock.instant()
        }

        private fun failIfAsked() {
            if (failures == 0) return
            failures--
            throw BugTrackerException("GitHub returned HTTP 401")
        }
    }

    private inner class FakeTriager : BugTriager {
        val texts = mutableListOf<String>()
        val offered = mutableListOf<List<Int>>()
        var answer: (String) -> Triage = { gameTriage() }

        override fun triage(title: String, text: String, open: List<BugIssue>): Triage {
            texts += text
            offered += open.map { it.number }
            return answer(title)
        }
    }

    private class FakeReplies : BugReplies {
        val sent = mutableListOf<Pair<String, String>>()
        val attempts = mutableListOf<String>()
        val closes = mutableListOf<Boolean?>()
        val deleted = mutableSetOf<String>()
        val failing = mutableSetOf<String>()
        var onSend: () -> Unit = {}

        override fun send(sourceId: String, text: String, messageId: Int, closes: Boolean?): Boolean {
            attempts += sourceId
            onSend()
            if (sourceId in failing) error("Discord is down")
            if (sourceId in deleted) return false
            sent += sourceId to text
            this.closes += closes
            return true
        }

        fun texts() = sent.map { it.second }
    }
}
