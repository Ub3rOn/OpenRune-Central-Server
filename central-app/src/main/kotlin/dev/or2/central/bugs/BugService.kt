package dev.or2.central.bugs

import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.slf4j.LoggerFactory

interface BugReplies {
    /**
     * Returns false when the post is gone. A retry has the same [messageId]. A source that can close
     * posts closes or reopens it after the message, unless [closes] is null.
     */
    fun send(sourceId: String, text: String, messageId: Int, closes: Boolean? = null): Boolean
}

/**
 * Turns stored reports into triaged issues and tells reporters what happened to them. Every attempt
 * is counted and delayed before it starts, so a crash halfway is handled like a failed attempt.
 */
class BugService(
    private val store: BugStore,
    private val tracker: BugTracker,
    private val triager: BugTriager?,
    private val replies: Map<String, BugReplies>,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val log = LoggerFactory.getLogger(BugService::class.java)
    /** Filing and triage both rewrite issues, each on its own thread. */
    private val issueLock = Any()
    private val fullPoll = AtomicBoolean(true)
    @Volatile private var lastPoll = Instant.EPOCH

    fun submit(report: BugReport) {
        guarded("Storing bug report of ${report.source} post ${report.sourceId}") {
            store.add(report, clock.instant())
        }
    }

    fun followUp(
        source: String,
        sourceId: String,
        authorId: String,
        messageId: String,
        text: String,
        attachments: Int,
    ) {
        guarded("Storing follow-up of $source post $sourceId") {
            store.addFollowUp(
                source, sourceId, authorId, messageId, text, attachments, MAX_FOLLOW_UPS, clock.instant(),
            )
        }
    }

    fun fileAndSend() {
        repeatWhile("Filing bug reports", ::fileNext)
        repeatWhile("Sending bug messages", ::sendNext)
    }

    fun triagePending() {
        if (triager == null) return
        repeatWhile("Triaging bug reports") { triageNext(triager) }
    }

    fun pollIssues() {
        val full = fullPoll.getAndSet(false)
        val start = clock.instant()
        val since = if (full) start.minus(FIRST_LOOKBACK) else lastPoll.minus(LOOKBACK)
        var complete = false
        guarded("Polling issues") {
            val issues = tracker.changedSince(since.truncatedTo(ChronoUnit.SECONDS))
            complete = issues.map { guarded("Announcing issue ${it.number}") { announce(it) } }.all { it }
        }
        if (complete) lastPoll = start else if (full) fullPoll.set(true)
    }

    /** Returns false when the round is over. */
    private fun fileNext(): Boolean {
        val now = clock.instant()
        val stored = store.nextUnfiled(now, now.minus(REPORTER_WINDOW), MAX_ISSUES_PER_WINDOW) ?: return false
        return attemptReport(stored, "Filing") {
            val report = stored.report
            val existing =
                if (stored.attempts == 0) null
                else tracker.findByMarker(BugIssueText.marker(report.source, report.sourceId))
            val number =
                existing
                    ?: tracker.create(
                        report.title,
                        BugIssueText.body(report, null),
                        setOf(NEEDS_TRIAGE, "source: ${report.source}"),
                    )
            store.setFiled(stored.id, number, "Thanks! Noted as bug #$number.", clock.instant())
            // Polls may have passed over changes made before the number was known.
            if (existing != null) fullPoll.set(true)
        }
    }

    private fun triageNext(triager: BugTriager): Boolean {
        val stored = store.nextUntriaged(clock.instant()) ?: return false
        return attemptReport(stored, "Triage") { triage(stored, triager) }
    }

    private fun triage(stored: StoredReport, triager: BugTriager) {
        val number = checkNotNull(stored.issueNumber)
        val before = tracker.get(number)
        if (!before.awaitsTriage()) return finishTriage(stored, before)
        val triage = if (stored.invalidTriages < MAX_INVALID_TRIAGES) ask(stored, number, triager) else null
        if (triage == null && stored.answerTriaged) return finishTriage(stored, before)
        synchronized(issueLock) { applyTriage(stored, triage) }
    }

    private fun applyTriage(stored: StoredReport, triage: Triage?) {
        val number = checkNotNull(stored.issueNumber)
        val issue = tracker.get(number)
        if (!issue.awaitsTriage()) return finishTriage(stored, issue)
        val part = triage?.part ?: BugPart.UNKNOWN
        val severity = triage?.severity ?: BugSeverity.NORMAL
        val question = nextQuestion(stored.asked, part, triage?.missing.orEmpty())
        tracker.update(
            number,
            triage?.title ?: stored.report.title,
            if (triage == null) issue.body else BugIssueText.withTriage(issue.body, triage),
            issue.labels - TRIAGE_LABELS + part.label + severity.label +
                listOfNotNull(NEEDS_INFO.takeIf { question != null }),
        )
        finishTriage(stored, issue, part, question)
    }

    private fun nextQuestion(asked: Set<BugQuestion>, part: BugPart, missing: List<BugQuestion>): BugQuestion? {
        if (asked.size >= MAX_QUESTIONS) return null
        val unclearPart = if (part == BugPart.UNKNOWN) listOf(BugQuestion.PART, BugQuestion.PLACE) else emptyList()
        return (unclearPart + (missing - BugQuestion.PART)).firstOrNull { it !in asked }
    }

    private fun finishTriage(
        stored: StoredReport,
        issue: BugIssue,
        part: BugPart = BugPart.UNKNOWN,
        question: BugQuestion? = null,
    ) {
        val number = issue.number
        val confirmation =
            when {
                !stored.answerTriaged || issue.closed -> null
                part == BugPart.UNKNOWN -> "Thanks, noted! I added it to bug #$number."
                else -> "Thanks, noted! Bug #$number is now filed under: ${part.label}."
            }
        val reply = listOfNotNull(confirmation, question?.text).joinToString("\n").ifEmpty { null }
        store.setTriaged(stored.id, question, reply, clock.instant())
    }

    /** Returns null after the last allowed invalid answer. */
    private fun ask(stored: StoredReport, number: Int, triager: BugTriager): Triage? {
        val text = (listOf(stored.report.body) + store.followUps(stored.id).map { it.text }).joinToString("\n\n")
        val open = tracker.open(MAX_OPEN_ISSUES + 1).filter { it.number != number }.take(MAX_OPEN_ISSUES)
        try {
            return triager.triage(stored.report.title, text, open)
        } catch (e: InvalidTriage) {
            store.countInvalidTriage(stored.id)
            if (stored.invalidTriages + 1 < MAX_INVALID_TRIAGES) throw e
            return null
        }
    }

    private fun announce(issue: BugIssue) {
        val number = issue.number
        val (state, text) =
            when {
                !issue.closed -> "open" to "Bug #$number has been reopened."
                DUPLICATE in issue.labels || issue.stateReason == DUPLICATE ->
                    "duplicate" to "Bug #$number was already reported and is being tracked."
                issue.stateReason == "completed" ->
                    "fixed" to "Bug #$number is fixed. Thanks for reporting! Still happening? Please make a new post."
                else -> "closed" to "Bug #$number was reviewed and closed."
            }
        store.setState(number, state, text, issue.closed, clock.instant())
    }

    private fun sendNext(): Boolean {
        val message = store.nextMessage(clock.instant(), MAX_MESSAGE_ATTEMPTS) ?: return false
        val attempts = message.attempts + 1
        store.retryMessageAt(message.id, attempts, retryTime(attempts))
        try {
            send(message)
            store.setMessageDone(message.id, clock.instant())
        } catch (e: Exception) {
            val outcome = if (attempts < MAX_MESSAGE_ATTEMPTS) "failed" else "given up"
            log.warn("Message {} of bug report {} {}: {}", message.id, message.reportId, outcome, describe(e))
            restoreInterrupt(e)
            store.retryMessageAt(message.id, attempts, retryTime(attempts))
        }
        return true
    }

    private fun send(message: BugMessage) {
        if (message.toIssue) {
            synchronized(issueLock) { addToIssue(message) }
            return
        }
        val target = checkNotNull(replies[message.source]) { "No replies for this source" }
        if (!target.send(message.sourceId, message.body, message.id, message.closes)) {
            log.info("Message {} of bug report {} dropped: the post is gone", message.id, message.reportId)
        }
    }

    /** A closed issue gets a comment, so that the owner notices it. */
    private fun addToIssue(message: BugMessage) {
        val issue = tracker.get(message.issueNumber)
        val body =
            if (issue.closed) null
            else BugIssueText.withFollowUp(issue.body, FollowUp(message.id, message.body, message.attachments))
        when (body) {
            null -> tracker.comment(issue.number, BugIssueText.comment(message.body, message.attachments))
            issue.body -> Unit
            else -> tracker.update(issue.number, issue.title, body, issue.labels)
        }
    }

    /** Returns false when the failure would also hit the other reports. */
    private fun attemptReport(stored: StoredReport, action: String, work: () -> Unit): Boolean {
        val attempts = stored.attempts + 1
        store.retryReportAt(stored.id, attempts, retryTime(attempts))
        try {
            work()
            return true
        } catch (e: Exception) {
            log.warn("{} of bug report {} failed: {}", action, stored.id, describe(e))
            restoreInterrupt(e)
            store.retryReportAt(stored.id, attempts, retryTime(attempts))
            return e !is BugTrackerException && e !is TriagerUnavailable
        }
    }

    private fun retryTime(attempts: Int): Instant =
        clock.instant().plus(Duration.ofMinutes(minOf(60L, 1L shl minOf(attempts - 1, 6))))

    private fun repeatWhile(action: String, next: () -> Boolean) {
        guarded(action) {
            while (!Thread.currentThread().isInterrupted && next()) Unit
        }
    }

    private fun guarded(action: String, work: () -> Unit): Boolean =
        try {
            work()
            true
        } catch (e: Exception) {
            log.warn("{} failed: {}", action, describe(e))
            restoreInterrupt(e)
            false
        }

    /** Other exceptions may quote report text in their message. */
    private fun describe(e: Exception): String =
        when (e) {
            is BugTrackerException, is TriagerUnavailable -> "${e.javaClass.simpleName}: ${e.message}"
            else -> e.javaClass.simpleName
        }

    private fun restoreInterrupt(e: Exception) {
        if (e is InterruptedException) Thread.currentThread().interrupt()
    }

    private fun BugIssue.awaitsTriage() =
        !closed && listOf(NEEDS_TRIAGE, NEEDS_INFO, BugPart.UNKNOWN.label).any { it in labels }

    private companion object {
        const val NEEDS_TRIAGE = "needs triage"
        const val NEEDS_INFO = "needs info"
        const val DUPLICATE = "duplicate"
        const val MAX_QUESTIONS = 3
        const val MAX_ISSUES_PER_WINDOW = 20
        const val MAX_FOLLOW_UPS = 20
        const val MAX_OPEN_ISSUES = 50
        const val MAX_INVALID_TRIAGES = 3
        const val MAX_MESSAGE_ATTEMPTS = 200
        val REPORTER_WINDOW: Duration = Duration.ofHours(1)
        val FIRST_LOOKBACK: Duration = Duration.ofDays(30)
        val LOOKBACK: Duration = Duration.ofMinutes(5)
        val TRIAGE_LABELS =
            BugPart.entries.map { it.label }.toSet() + BugSeverity.entries.map { it.label } + NEEDS_TRIAGE + NEEDS_INFO
    }
}
