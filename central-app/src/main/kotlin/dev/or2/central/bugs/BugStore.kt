package dev.or2.central.bugs

import dev.or2.central.admin.inTransaction
import dev.or2.sql.OpenRuneSql
import java.sql.Connection
import java.sql.ResultSet
import java.time.Instant
import java.time.ZoneOffset
import javax.sql.DataSource

class StoredReport(
    val id: Int,
    val report: BugReport,
    val issueNumber: Int?,
    val attempts: Int,
    val invalidTriages: Int,
    val answerTriaged: Boolean,
    val asked: Set<BugQuestion>,
)

class BugMessage(
    val id: Int,
    val reportId: Int,
    val toIssue: Boolean,
    val body: String,
    val attachments: Int,
    val attempts: Int,
    val source: String,
    val sourceId: String,
    val issueNumber: Int,
    /** Null when the message changes nothing to the post. */
    val closes: Boolean?,
)

class BugStore(private val dataSource: DataSource) {
    fun add(report: BugReport, now: Instant) {
        dataSource.inTransaction { conn ->
            conn.update(
                "report_insert",
                report.source,
                report.sourceId,
                report.url,
                report.reporterId,
                report.reporterName,
                report.title,
                report.body,
                report.attachments,
                now,
                now,
            )
        }
    }

    /** Skips reporters who already have [limit] issues filed after [filedAfter]. */
    fun nextUnfiled(now: Instant, filedAfter: Instant, limit: Int): StoredReport? =
        dataSource.inTransaction { conn ->
            conn.queryOne("report_next_unfiled", now, filedAfter, limit) { it.storedReport() }
        }

    fun nextUntriaged(now: Instant): StoredReport? =
        dataSource.inTransaction { conn -> conn.queryOne("report_next_untriaged", now) { it.storedReport() } }

    fun retryReportAt(id: Int, attempts: Int, at: Instant) {
        dataSource.inTransaction { conn -> conn.update("report_retry_at", attempts, at, id) }
    }

    fun setFiled(id: Int, issueNumber: Int, reply: String, now: Instant) {
        dataSource.inTransaction { conn ->
            if (conn.update("report_set_filed", issueNumber, now, now, id) == 1) conn.addReply(id, reply, now)
        }
    }

    fun countInvalidTriage(id: Int) {
        dataSource.inTransaction { conn -> conn.update("report_count_invalid_triage", id) }
    }

    /** After [question] the next message of the reporter counts as an answer and starts a new triage. */
    fun setTriaged(id: Int, question: BugQuestion?, reply: String?, now: Instant) {
        dataSource.inTransaction { conn ->
            conn.update("report_set_triaged", id)
            if (question != null) conn.update("report_set_question_asked", question.key, id)
            if (reply != null) conn.addReply(id, reply, now)
        }
    }

    fun setState(issueNumber: Int, state: String, reply: String, closes: Boolean, now: Instant) {
        dataSource.inTransaction { conn ->
            conn.queryOne("report_set_state", state, issueNumber, state) { it.getInt(1) }
                ?.let { conn.addReply(it, reply, now, closes) }
        }
    }

    fun addFollowUp(
        source: String,
        sourceId: String,
        authorId: String,
        messageId: String,
        text: String,
        attachments: Int,
        limit: Int,
        now: Instant,
    ) {
        dataSource.inTransaction { conn ->
            // The row lock keeps concurrent follow-ups within the limit.
            val id =
                conn.queryOne("report_lock_for_follow_up", source, sourceId, authorId) { it.getInt(1) }
                    ?: return@inTransaction
            val count = conn.queryOne("follow_up_count", id) { it.getInt(1) } ?: 0
            if (count >= limit) return@inTransaction
            if (conn.update("message_insert", id, "issue", messageId, text, attachments, now, null) == 1) {
                conn.update("report_triage_answer", now, id)
            }
        }
    }

    fun followUps(reportId: Int): List<FollowUp> =
        dataSource.inTransaction { conn ->
            conn.queryList("follow_ups", reportId) {
                FollowUp(it.getInt("id"), it.getString("body"), it.getInt("attachments"))
            }
        }

    /** Leaves out a message while an earlier one of the same report to the same target is still waiting. */
    fun nextMessage(now: Instant, maxAttempts: Int): BugMessage? =
        dataSource.inTransaction { conn ->
            conn.queryOne("message_next", maxAttempts, now, maxAttempts) {
                BugMessage(
                    id = it.getInt("id"),
                    reportId = it.getInt("report_id"),
                    toIssue = it.getString("target") == "issue",
                    body = it.getString("body"),
                    attachments = it.getInt("attachments"),
                    attempts = it.getInt("attempts"),
                    source = it.getString("source"),
                    sourceId = it.getString("source_id"),
                    issueNumber = it.getInt("issue_number"),
                    closes = it.getObject("closes") as Boolean?,
                )
            }
        }

    fun retryMessageAt(id: Int, attempts: Int, at: Instant) {
        dataSource.inTransaction { conn -> conn.update("message_retry_at", attempts, at, id) }
    }

    fun setMessageDone(id: Int, now: Instant) {
        dataSource.inTransaction { conn -> conn.update("message_set_done", now, id) }
    }

    private fun Connection.addReply(reportId: Int, text: String, now: Instant, closes: Boolean? = null) {
        update("message_insert", reportId, "reporter", null, text, 0, now, closes)
    }

    private fun ResultSet.storedReport() =
        StoredReport(
            id = getInt("id"),
            report =
                BugReport(
                    source = getString("source"),
                    sourceId = getString("source_id"),
                    url = getString("url"),
                    reporterId = getString("reporter_id"),
                    reporterName = getString("reporter_name"),
                    title = getString("title"),
                    body = getString("body"),
                    attachments = getInt("attachments"),
                ),
            issueNumber = getInt("issue_number").takeUnless { wasNull() },
            attempts = getInt("attempts"),
            invalidTriages = getInt("invalid_triages"),
            answerTriaged = getBoolean("answer_triaged"),
            asked = getString("asked").split(',').mapNotNullTo(mutableSetOf()) { key ->
                BugQuestion.entries.find { it.key == key }
            },
        )
}

private fun Connection.prepare(name: String, params: Array<out Any?>) =
    prepareStatement(OpenRuneSql.text("central/bugs/$name.sql")).also { ps ->
        params.forEachIndexed { i, value ->
            ps.setObject(
                i + 1,
                when (value) {
                    is Instant -> value.atOffset(ZoneOffset.UTC)
                    // PostgreSQL refuses text with NUL characters.
                    is String -> value.replace("\u0000", "")
                    else -> value
                },
            )
        }
    }

private fun <T> Connection.queryList(name: String, vararg params: Any?, map: (ResultSet) -> T): List<T> =
    prepare(name, params).use { ps ->
        ps.executeQuery().use { rs -> buildList { while (rs.next()) add(map(rs)) } }
    }

private fun <T> Connection.queryOne(name: String, vararg params: Any?, map: (ResultSet) -> T): T? =
    queryList(name, *params, map = map).firstOrNull()

private fun Connection.update(name: String, vararg params: Any?): Int = prepare(name, params).use { it.executeUpdate() }
