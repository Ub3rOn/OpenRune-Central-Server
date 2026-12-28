package dev.or2.central.bugs

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.security.MessageDigest
import java.time.Clock
import java.time.Duration
import java.time.Instant
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory

/** Reads bug reports from the topics of one phpBB forum and answers in them, through `dodian/bugtracker`. */
class ForumBugs internal constructor(
    url: String,
    private val secret: String,
    private val clock: Clock,
    private val limit: Duration,
    private val service: () -> BugService,
) : BugReplies {
    constructor(url: String, secret: String, service: () -> BugService) :
        this(url, secret, Clock.systemUTC(), Duration.ofSeconds(15), service)

    private val log = LoggerFactory.getLogger(ForumBugs::class.java)
    private val base = url.trimEnd('/')
    private val client =
        HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(5))
            .build()

    private var lastPost = 0L
    private var lastSweep: Instant? = null
    private var failing = false

    /**
     * Reads what is new. Every [SWEEP_EVERY] it starts over from [WINDOW] ago, for posts that were
     * approved or moved to the forum later; the service skips what it already has.
     */
    fun poll() {
        try {
            val now = clock.instant()
            val sweep = lastSweep.let { it == null || now >= it + SWEEP_EVERY }
            if (sweep) lastPost = 0
            read(now)
            if (sweep) lastSweep = now
            if (failing) log.info("Reading forum bugs works again")
            failing = false
        } catch (e: Exception) {
            if (e is InterruptedException) Thread.currentThread().interrupt()
            if (!failing) log.warn("Reading forum bugs failed: {}", describe(e))
            failing = true
        }
    }

    private fun read(now: Instant) {
        val since = now.minus(WINDOW).epochSecond
        do {
            val request = PostsRequest(lastPost, since)
            val page = call("/bugtracker/posts", json.encodeToString(request), Page.serializer())
            page.posts.forEach(::handle)
            val next = page.posts.maxOfOrNull { it.id } ?: lastPost
            if (page.more && next <= lastPost) throw ForumUnavailable("Forum repeats itself")
            lastPost = maxOf(lastPost, next)
        } while (page.more && !Thread.currentThread().isInterrupted)
    }

    private fun handle(post: Post) {
        val sourceId = post.topic.toString()
        if (post.first) {
            service().submit(
                BugReport(
                    source = FORUM_SOURCE,
                    sourceId = sourceId,
                    url = "$base/viewtopic.php?t=${post.topic}",
                    reporterId = post.author.toString(),
                    reporterName = post.name,
                    title = post.title,
                    body = post.text,
                    attachments = post.attachments,
                ),
            )
        } else if (post.author == post.owner) {
            service().followUp(
                source = FORUM_SOURCE,
                sourceId = sourceId,
                authorId = post.author.toString(),
                messageId = post.id.toString(),
                text = post.text,
                attachments = post.attachments,
            )
        }
    }

    /** The key lets the forum recognise a reply it already placed when its answer was lost. */
    override fun send(sourceId: String, text: String, messageId: Int, closes: Boolean?): Boolean {
        val key = sha256("$sourceId\n$messageId\n$text".toByteArray()).hex()
        val request = ReplyRequest(sourceId.toLong(), key, text, closes)
        return call("/bugtracker/reply", json.encodeToString(request), ReplyResult.serializer()).placed
    }

    private fun <T> call(path: String, body: String, serializer: KSerializer<T>): T {
        val timestamp = clock.instant().epochSecond.toString()
        val request =
            HttpRequest.newBuilder(URI.create("$base/app.php$path"))
                .header("Content-Type", "application/json")
                .header("User-Agent", "uberon-central")
                .header("X-Bugtracker-Timestamp", timestamp)
                .header("X-Bugtracker-Signature", sign(secret, path, timestamp, body))
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build()
        val response = client.sendWithin(request, limit)
        if (response.statusCode() != 200) throw ForumUnavailable("Forum returned HTTP ${response.statusCode()}")
        return json.decodeFromString(serializer, response.body())
    }

    /** Other exceptions may quote post text. */
    private fun describe(e: Exception): String =
        if (e is ForumUnavailable) e.message.orEmpty() else e.javaClass.simpleName

    @Serializable
    private class PostsRequest(val after: Long, val since: Long)

    @Serializable
    private class ReplyRequest(val topic: Long, val key: String, val text: String, val lock: Boolean? = null)

    @Serializable
    private class ReplyResult(val placed: Boolean)

    @Serializable
    private class Page(val posts: List<Post>, val more: Boolean)

    @Serializable
    private class Post(
        val id: Long,
        val topic: Long,
        val first: Boolean,
        val author: Long,
        val owner: Long,
        val name: String,
        val title: String,
        val text: String,
        val attachments: Int,
    )

    companion object {
        const val FORUM_SOURCE = "forum"
        private val WINDOW: Duration = Duration.ofDays(14)
        private val SWEEP_EVERY: Duration = Duration.ofHours(1)
        private val json = Json { ignoreUnknownKeys = true }

        internal fun sign(secret: String, path: String, timestamp: String, body: String): String {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(secret.toByteArray(), "HmacSHA256"))
            return mac.doFinal("$path\n$timestamp\n${sha256(body.toByteArray()).hex()}".toByteArray()).hex()
        }

        private fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

        private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }
    }
}

private class ForumUnavailable(message: String) : Exception(message)
