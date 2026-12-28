package dev.or2.central.bugs

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.Instant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

class GitHubIssues internal constructor(
    repo: String,
    private val token: String,
    baseUrl: String,
    private val limit: Duration,
) : BugTracker {
    constructor(
        repo: String,
        token: String,
        baseUrl: String = "https://api.github.com",
    ) : this(repo, token, baseUrl, Duration.ofSeconds(15))

    private val issuesUrl = "${baseUrl.trimEnd('/')}/repos/$repo/issues"
    private val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()

    override fun findByMarker(marker: String): Int? =
        list("?state=all&sort=created&direction=desc&per_page=$PAGE_SIZE")
            .firstOrNull { BugIssueText.hasMarker(it.body, marker) }
            ?.number

    override fun create(title: String, body: String, labels: Set<String>): Int =
        call("POST", "", issueJson(title, body, labels)) { json, _ ->
            json.jsonObject.getValue("number").jsonPrimitive.int
        }

    override fun get(number: Int): BugIssue =
        call("GET", "/$number") { json, _ -> issue(json.jsonObject) }

    override fun update(number: Int, title: String, body: String, labels: Set<String>) {
        call("PATCH", "/$number", issueJson(title, body, labels)) { _, _ -> }
    }

    override fun comment(number: Int, text: String) {
        call("POST", "/$number/comments", buildJsonObject { put("body", text) }) { _, _ -> }
    }

    override fun open(limit: Int): List<BugIssue> =
        list("?state=open&sort=created&direction=desc&per_page=$PAGE_SIZE")
            .take(limit.coerceIn(0, PAGE_SIZE))

    override fun changedSince(since: Instant): List<BugIssue> {
        val issues = mutableListOf<BugIssue>()
        var page = 1
        do {
            val query = "?state=all&since=$since&per_page=$PAGE_SIZE&page=${page++}"
            val more =
                call("GET", query) { json, response ->
                    issues += issues(json)
                    response.headers().allValues("Link").any { "rel=\"next\"" in it }
                }
        } while (more)
        return issues.distinctBy { it.number }
    }

    private fun list(query: String): List<BugIssue> = call("GET", query) { json, _ -> issues(json) }

    private fun issues(json: JsonElement): List<BugIssue> =
        json.jsonArray.map { it.jsonObject }.filterNot { "pull_request" in it }.map(::issue)

    private fun issue(json: JsonObject): BugIssue =
        BugIssue(
            number = json.getValue("number").jsonPrimitive.int,
            title = json.getValue("title").jsonPrimitive.content,
            body = json["body"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            labels =
                json.getValue("labels").jsonArray.mapTo(linkedSetOf()) {
                    it.jsonObject.getValue("name").jsonPrimitive.content
                },
            closed = json.getValue("state").jsonPrimitive.content == "closed",
            stateReason = json["state_reason"]?.jsonPrimitive?.contentOrNull,
        )

    private fun issueJson(title: String, body: String, labels: Set<String>): JsonObject =
        buildJsonObject {
            put("title", title)
            put("body", body)
            putJsonArray("labels") { labels.forEach { add(JsonPrimitive(it)) } }
        }

    /** Failures carry no cause, since that could quote the token or the response body. */
    private fun <T> call(
        method: String,
        path: String,
        body: JsonObject? = null,
        read: (JsonElement, HttpResponse<String>) -> T,
    ): T {
        val target = "$method issues${path.substringBefore('?')}"
        try {
            val publisher =
                body?.let { HttpRequest.BodyPublishers.ofString(it.toString()) }
                    ?: HttpRequest.BodyPublishers.noBody()
            val request =
                HttpRequest.newBuilder(URI.create(issuesUrl + path))
                    .header("Authorization", "Bearer $token")
                    .header("Accept", "application/vnd.github+json")
                    .header("X-GitHub-Api-Version", "2022-11-28")
                    .method(method, publisher)
                    .build()
            val response = client.sendWithin(request, limit)
            if (response.statusCode() !in 200..299) {
                throw BugTrackerException("GitHub returned HTTP ${response.statusCode()}: $target")
            }
            return read(Json.parseToJsonElement(response.body()), response)
        } catch (e: BugTrackerException) {
            throw e
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw BugTrackerException("GitHub request interrupted: $target")
        } catch (e: Exception) {
            throw BugTrackerException("GitHub request failed (${e.javaClass.simpleName}): $target")
        }
    }

    private companion object {
        const val PAGE_SIZE = 100
    }
}
