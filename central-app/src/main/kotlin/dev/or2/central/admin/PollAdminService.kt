package dev.or2.central.admin

import java.sql.Connection
import java.sql.ResultSet
import java.sql.Timestamp
import javax.sql.DataSource
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.postgresql.util.PSQLException

/** The in-game booth has one answer varbit per question and 4-bit varbits for the choice. */
private const val MAX_QUESTIONS = 4
private const val MAX_OPTIONS = 15
private const val MAX_POLL_TITLE = 80
private const val MAX_DESCRIPTION = 2_000
private const val MAX_QUESTION_TEXT = 200
private const val MAX_OPTION_TEXT = 80
private const val RAISE_EXCEPTION_STATE = "P0001"
private val STATUSES = setOf("draft", "open", "closed")

@Serializable
data class QuestionInput(val text: String? = null, val options: List<String?>? = null)

@Serializable
data class PollInput(
    val title: String? = null,
    val description: String? = null,
    val closesAt: String? = null,
    val questions: List<QuestionInput>? = null,
)

@Serializable
data class TestVoteRequest(val voterName: String? = null, val answers: List<Int> = emptyList())

@Serializable
data class PollSummary(
    val id: Int,
    val title: String,
    val description: String,
    val status: String,
    val effectiveStatus: String,
    val closesAt: String?,
    val openedAt: String?,
    val closedAt: String?,
    val createdAt: String,
    val updatedAt: String,
    val votes: Int,
    val questionCount: Int,
)

@Serializable
data class PollOption(val id: Int, val position: Int, val text: String, val votes: Int, val permille: Int)

@Serializable
data class PollQuestion(val id: Int, val position: Int, val text: String, val total: Int, val options: List<PollOption>)

@Serializable
data class PollVoter(val voterName: String, val accountId: Long?, val world: Long?, val votedAt: String)

@Serializable
data class PollDetail(
    val id: Int,
    val title: String,
    val description: String,
    val status: String,
    val effectiveStatus: String,
    val closesAt: String?,
    val openedAt: String?,
    val closedAt: String?,
    val createdAt: String,
    val updatedAt: String,
    val votes: Int,
    val questionCount: Int,
    val questions: List<PollQuestion>,
    val recentVotes: List<PollVoter>,
)

@Serializable
data class PollCreated(val id: Int)

@Serializable
data class VotesRemoved(val removed: Int)

private data class PollFields(val title: String, val description: String, val closesAt: Timestamp?)

private data class Question(val text: String, val options: List<String>)

private data class LockedPoll(val title: String, val closesAt: Timestamp?)

private data class ResultRow(val questionId: Int, val questionPosition: Int, val questionText: String, val option: PollOption)

class PollAdminService(private val dataSource: DataSource, private val audit: AdminAuditRepository) {
    fun list(actor: AdminPrincipal): AdminResult<List<PollSummary>> =
        view(actor) { conn -> conn.queryList("poll_list", map = ::summary) }

    fun get(actor: AdminPrincipal, id: Int): AdminResult<PollDetail> = view(actor) { conn -> detail(conn, id) }

    fun create(actor: AdminPrincipal, input: PollInput): AdminResult<PollCreated> =
        edit(actor) { conn ->
            val fields = validateFields(input)
            val questions = validateQuestions(input.questions.orEmpty())
            val id = conn.queryOne("poll_insert", fields.title, fields.description, fields.closesAt) { it.getInt(1) }!!
            insertQuestions(conn, id, questions)
            log(conn, actor, "poll.create", id, fields.title)
            PollCreated(id)
        }

    /** Title, description and closing date can always change; questions only while nobody voted. */
    fun update(actor: AdminPrincipal, id: Int, input: PollInput): AdminResult<PollDetail> =
        edit(actor) { conn ->
            lock(conn, id)
            val votes = voteCount(conn, id)
            if (votes > 0 && input.questions != null && !sameStructure(detail(conn, id).questions, input.questions)) {
                fail(409, "This poll already has votes; its questions and options can no longer change.")
            }
            val fields = validateFields(input)
            val questions = input.questions?.takeIf { votes == 0 }?.let(::validateQuestions)
            conn.update("poll_update", fields.title, fields.description, fields.closesAt, id)
            if (questions != null) {
                conn.update("poll_questions_delete", id)
                insertQuestions(conn, id, questions)
            }
            log(conn, actor, "poll.update", id, fields.title)
            detail(conn, id)
        }

    fun setStatus(actor: AdminPrincipal, id: Int, status: String): AdminResult<PollDetail> =
        edit(actor) { conn ->
            if (status !in STATUSES) fail(400, "Unknown status $status")
            val poll = lock(conn, id)
            if (status == "draft" && voteCount(conn, id) > 0) fail(400, "A poll with votes cannot go back to draft.")
            if (status == "open") {
                val questions = conn.queryOne("poll_question_count", id) { it.getInt(1) } ?: 0
                if (questions == 0) fail(400, "A poll needs questions before it can open.")
                if (poll.closesAt != null && poll.closesAt.time <= System.currentTimeMillis()) {
                    fail(400, "The closing date is in the past; move it first.")
                }
            }
            conn.update("poll_set_status", status, status, status, status, id)
            log(conn, actor, "poll.status", id, poll.title) { put("status", JsonPrimitive(status)) }
            detail(conn, id)
        }

    fun delete(actor: AdminPrincipal, id: Int): AdminResult<DeletedResponse> =
        edit(actor) { conn ->
            val poll = lock(conn, id)
            conn.update("poll_delete", id)
            log(conn, actor, "poll.delete", id, poll.title)
            DeletedResponse(true)
        }

    fun clearVotes(actor: AdminPrincipal, id: Int): AdminResult<VotesRemoved> =
        edit(actor) { conn ->
            val poll = lock(conn, id)
            val removed = conn.update("poll_votes_delete", id)
            log(conn, actor, "poll.clear_votes", id, poll.title) { put("removed", JsonPrimitive(removed)) }
            VotesRemoved(removed)
        }

    /** Votes through the same database function the game server calls. */
    fun testVote(actor: AdminPrincipal, id: Int, request: TestVoteRequest): AdminResult<PollDetail> =
        edit(actor) { conn ->
            val voter = request.voterName.orEmpty().trim()
            if (voter.isEmpty()) fail(400, "voterName is required")
            if (request.answers.any { it !in 0 until MAX_OPTIONS }) fail(400, "Answers must be option positions")
            val poll = lock(conn, id)
            if (!castVote(conn, id, voter, request.answers)) fail(409, "$voter already voted.")
            log(conn, actor, "poll.test_vote", id, poll.title) { put("voterName", JsonPrimitive(voter)) }
            detail(conn, id)
        }

    private fun castVote(conn: Connection, id: Int, voter: String, answers: List<Int>): Boolean {
        val positions = conn.createArrayOf("int2", answers.map { it.toShort() }.toTypedArray())
        return try {
            conn.queryOne("poll_cast_vote", id, voter, positions) { it.getBoolean(1) } == true
        } catch (e: PSQLException) {
            if (e.sqlState != RAISE_EXCEPTION_STATE) throw e
            fail(400, e.serverErrorMessage?.message ?: "Vote refused")
        }
    }

    private fun <T> view(actor: AdminPrincipal, block: (Connection) -> T): AdminResult<T> {
        AdminPolicy.check(actor.rank, AdminAction.ViewContent).failOn()?.let { return it }
        return dataSource.inAdminTransaction(block)
    }

    private fun <T> edit(actor: AdminPrincipal, block: (Connection) -> T): AdminResult<T> {
        AdminPolicy.check(actor.rank, AdminAction.EditContent).failOn()?.let { return it }
        return dataSource.inAdminTransaction(block)
    }

    /** Locks the poll row, which also holds back cast_poll_vote until the transaction ends. */
    private fun lock(conn: Connection, id: Int): LockedPoll =
        conn.queryOne("poll_lock", id) { LockedPoll(it.getString("title"), it.getTimestamp("closes_at")) }
            ?: fail(404, "Poll not found")

    private fun voteCount(conn: Connection, id: Int): Int = conn.queryOne("poll_vote_count", id) { it.getInt(1) } ?: 0

    private fun detail(conn: Connection, id: Int): PollDetail {
        val poll = conn.queryOne("poll_by_id", id, map = ::summary) ?: fail(404, "Poll not found")
        return PollDetail(
            id = poll.id,
            title = poll.title,
            description = poll.description,
            status = poll.status,
            effectiveStatus = poll.effectiveStatus,
            closesAt = poll.closesAt,
            openedAt = poll.openedAt,
            closedAt = poll.closedAt,
            createdAt = poll.createdAt,
            updatedAt = poll.updatedAt,
            votes = poll.votes,
            questionCount = poll.questionCount,
            questions = questions(conn, id),
            recentVotes = conn.queryList("poll_recent_votes", id, map = ::voter),
        )
    }

    private fun questions(conn: Connection, id: Int): List<PollQuestion> =
        conn
            .queryList("poll_results", id) { rs ->
                ResultRow(
                    rs.getInt("question_id"),
                    rs.getInt("question_position"),
                    rs.getString("question_text"),
                    PollOption(
                        rs.getInt("option_id"),
                        rs.getInt("option_position"),
                        rs.getString("option_text"),
                        rs.getInt("votes"),
                        permille = 0,
                    ),
                )
            }.groupBy { it.questionId }
            .map { (questionId, rows) ->
                val total = rows.sumOf { it.option.votes }
                PollQuestion(
                    id = questionId,
                    position = rows.first().questionPosition,
                    text = rows.first().questionText,
                    total = total,
                    options = rows.map { it.option.copy(permille = if (total == 0) 0 else (it.option.votes * 1000L / total).toInt()) },
                )
            }

    private fun validateFields(input: PollInput): PollFields {
        val title = input.title.orEmpty().trim()
        if (title.isEmpty() || title.length > MAX_POLL_TITLE) fail(400, "Title must be 1-$MAX_POLL_TITLE characters.")
        val description = input.description.orEmpty().trim()
        if (description.length > MAX_DESCRIPTION) fail(400, "Description is too long (max $MAX_DESCRIPTION).")
        return PollFields(title, description, parseInstant(input.closesAt, "closesAt"))
    }

    private fun validateQuestions(questions: List<QuestionInput>): List<Question> {
        if (questions.size !in 1..MAX_QUESTIONS) {
            fail(400, "A poll needs 1-$MAX_QUESTIONS questions (the booth has $MAX_QUESTIONS answer slots).")
        }
        return questions.mapIndexed { qi, question ->
            val text = question.text.orEmpty().trim()
            if (text.isEmpty() || text.length > MAX_QUESTION_TEXT) {
                fail(400, "Question ${qi + 1} needs 1-$MAX_QUESTION_TEXT characters of text.")
            }
            val options = question.options.orEmpty().map { it.orEmpty().trim() }
            if (options.size !in 2..MAX_OPTIONS) fail(400, "Question ${qi + 1} needs 2-$MAX_OPTIONS options.")
            options.forEachIndexed { oi, option ->
                if (option.isEmpty() || option.length > MAX_OPTION_TEXT) {
                    fail(400, "Question ${qi + 1}, option ${oi + 1} needs 1-$MAX_OPTION_TEXT characters.")
                }
            }
            Question(text, options)
        }
    }

    private fun sameStructure(current: List<PollQuestion>, requested: List<QuestionInput>): Boolean =
        current.map { q -> Question(q.text, q.options.map { it.text }) } ==
            requested.map { q -> Question(q.text.orEmpty().trim(), q.options.orEmpty().map { it.orEmpty().trim() }) }

    private fun insertQuestions(conn: Connection, pollId: Int, questions: List<Question>) {
        questions.forEachIndexed { qi, question ->
            val questionId = conn.queryOne("poll_question_insert", pollId, qi, question.text) { it.getInt(1) }!!
            question.options.forEachIndexed { oi, option -> conn.update("poll_option_insert", questionId, oi, option) }
        }
    }

    private fun log(
        conn: Connection,
        actor: AdminPrincipal,
        action: String,
        pollId: Int,
        title: String,
        extra: JsonObjectBuilder.() -> Unit = {},
    ) {
        audit.insert(
            conn,
            actor.accountId,
            actor.username,
            action,
            null,
            buildJsonObject {
                put("pollId", JsonPrimitive(pollId))
                put("title", JsonPrimitive(title))
                extra()
            },
        )
    }

    private fun summary(rs: ResultSet): PollSummary {
        val status = rs.getString("status")
        return PollSummary(
            id = rs.getInt("id"),
            title = rs.getString("title"),
            description = rs.getString("description"),
            status = status,
            effectiveStatus = rs.getString("effective_status") ?: status,
            closesAt = rs.isoOrNull("closes_at"),
            openedAt = rs.isoOrNull("opened_at"),
            closedAt = rs.isoOrNull("closed_at"),
            createdAt = rs.isoOrNull("created_at")!!,
            updatedAt = rs.isoOrNull("updated_at")!!,
            votes = rs.getInt("votes"),
            questionCount = rs.getInt("questions"),
        )
    }

    private fun voter(rs: ResultSet) =
        PollVoter(
            voterName = rs.getString("voter_name"),
            accountId = rs.longOrNull("account_id"),
            world = rs.longOrNull("world"),
            votedAt = rs.isoOrNull("voted_at")!!,
        )
}
