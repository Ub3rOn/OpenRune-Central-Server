package dev.or2.central.admin

import java.sql.Connection
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.Instant
import java.time.format.DateTimeParseException
import javax.sql.DataSource
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

private const val MAX_NEWS_TITLE = 80
private const val MAX_NEWS_BODY = 20_000
private val LINE_BREAK = Regex("\r\n?")

@Serializable
data class NewsInput(val title: String? = null, val body: String? = null)

@Serializable
data class PublishRequest(val publishedAt: String? = null)

@Serializable
data class NewsPost(
    val id: Int,
    val title: String,
    val body: String,
    val status: String,
    val effectiveStatus: String,
    val onWelcomeScreen: Boolean,
    val publishedAt: String?,
    val createdAt: String,
    val updatedAt: String,
)

@Serializable
data class NewsList(val posts: List<NewsPost>, val latest: NewsPost?)

/** An empty value means "not set"; anything else must be an ISO-8601 instant. */
internal fun parseInstant(value: String?, name: String): Timestamp? {
    if (value.isNullOrBlank()) return null
    return try {
        Timestamp.from(Instant.parse(value))
    } catch (e: DateTimeParseException) {
        fail(400, "$name is not a valid date.")
    }
}

class NewsAdminService(private val dataSource: DataSource, private val audit: AdminAuditRepository) {
    fun list(actor: AdminPrincipal): AdminResult<NewsList> =
        view(actor) { conn ->
            val posts = posts(conn)
            NewsList(posts, posts.firstOrNull { it.onWelcomeScreen })
        }

    fun get(actor: AdminPrincipal, id: Int): AdminResult<NewsPost> = view(actor) { conn -> post(conn, id) }

    fun create(actor: AdminPrincipal, input: NewsInput): AdminResult<NewsPost> =
        edit(actor) { conn ->
            val (title, body) = validate(input)
            val id = conn.queryOne("news_insert", title, body) { it.getInt(1) }!!
            log(conn, actor, "news.create", id, title)
            post(conn, id)
        }

    fun update(actor: AdminPrincipal, id: Int, input: NewsInput): AdminResult<NewsPost> =
        edit(actor) { conn ->
            val (title, body) = validate(input)
            change(conn, actor, "news.update", id, "news_update", title, body, id)
            post(conn, id)
        }

    /**
     * Publishes at [PublishRequest.publishedAt] (a future date schedules the post). Without a date a
     * draft goes live now and a published post keeps its date.
     */
    fun publish(actor: AdminPrincipal, id: Int, request: PublishRequest): AdminResult<NewsPost> =
        edit(actor) { conn ->
            change(conn, actor, "news.publish", id, "news_publish", parseInstant(request.publishedAt, "publishedAt"), id)
            post(conn, id)
        }

    fun unpublish(actor: AdminPrincipal, id: Int): AdminResult<NewsPost> =
        edit(actor) { conn ->
            change(conn, actor, "news.unpublish", id, "news_unpublish", id)
            post(conn, id)
        }

    fun delete(actor: AdminPrincipal, id: Int): AdminResult<DeletedResponse> =
        edit(actor) { conn ->
            change(conn, actor, "news.delete", id, "news_delete", id)
            DeletedResponse(true)
        }

    private fun <T> view(actor: AdminPrincipal, block: (Connection) -> T): AdminResult<T> {
        AdminPolicy.check(actor.rank, AdminAction.ViewContent).failOn()?.let { return it }
        return dataSource.inAdminTransaction(block)
    }

    private fun <T> edit(actor: AdminPrincipal, block: (Connection) -> T): AdminResult<T> {
        AdminPolicy.check(actor.rank, AdminAction.EditContent).failOn()?.let { return it }
        return dataSource.inAdminTransaction(block)
    }

    private fun change(conn: Connection, actor: AdminPrincipal, action: String, id: Int, sql: String, vararg params: Any?) {
        val title = conn.queryOne(sql, *params) { it.getString(1) } ?: fail(404, "News post not found")
        log(conn, actor, action, id, title)
    }

    private fun posts(conn: Connection) = conn.queryList("news_list", map = ::row)

    private fun post(conn: Connection, id: Int): NewsPost =
        posts(conn).firstOrNull { it.id == id } ?: fail(404, "News post not found")

    private fun validate(input: NewsInput): Pair<String, String> {
        val title = input.title.orEmpty().trim()
        if (title.isEmpty() || title.length > MAX_NEWS_TITLE) fail(400, "Title must be 1-$MAX_NEWS_TITLE characters.")
        val body = input.body.orEmpty().replace(LINE_BREAK, "\n").trimEnd()
        if (body.length > MAX_NEWS_BODY) fail(400, "The post is too long (max $MAX_NEWS_BODY characters).")
        return title to body
    }

    private fun log(conn: Connection, actor: AdminPrincipal, action: String, id: Int, title: String) {
        audit.insert(
            conn,
            actor.accountId,
            actor.username,
            action,
            null,
            buildJsonObject {
                put("newsId", JsonPrimitive(id))
                put("title", JsonPrimitive(title))
            },
        )
    }

    private fun row(rs: ResultSet): NewsPost {
        val status = rs.getString("status")
        return NewsPost(
            id = rs.getInt("id"),
            title = rs.getString("title"),
            body = rs.getString("body"),
            status = status,
            effectiveStatus = if (rs.getBoolean("scheduled")) "scheduled" else status,
            onWelcomeScreen = rs.getBoolean("on_welcome_screen"),
            publishedAt = rs.isoOrNull("published_at"),
            createdAt = rs.isoOrNull("created_at")!!,
            updatedAt = rs.isoOrNull("updated_at")!!,
        )
    }
}
