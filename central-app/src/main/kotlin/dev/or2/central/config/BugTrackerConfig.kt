package dev.or2.central.config

import java.net.URI

class BugTrackerConfig(
    val channelId: Long = 0,
    val githubRepo: String = "",
    val githubToken: String = "",
    val modelUrl: String = "",
    val modelName: String = "",
    val modelKey: String = "",
    val forumUrl: String = "",
    val forumSecret: String = "",
) {
    val enabled: Boolean
        get() = channelId != 0L && isOwnerAndName(githubRepo) && githubToken.isNotBlank()

    val triageEnabled: Boolean
        get() = modelUrl.isNotBlank() && modelName.isNotBlank()

    val forumEnabled: Boolean
        get() = isHttps(forumUrl) && forumSecret.isNotBlank()

    /** The missing or invalid keys. The model and the forum are optional, half of one is not. */
    fun invalidKeys(): List<String> = buildList {
        if (channelId == 0L) add("channel-id")
        if (!isOwnerAndName(githubRepo)) add("github-repo")
        if (githubToken.isBlank()) add("github-token")
        if (modelUrl.isNotBlank() || modelName.isNotBlank() || modelKey.isNotBlank()) {
            if (modelUrl.isBlank()) add("model-url")
            if (modelName.isBlank()) add("model-name")
        }
        if (forumUrl.isNotBlank() || forumSecret.isNotBlank()) {
            if (!isHttps(forumUrl)) add("forum-url")
            if (forumSecret.isBlank()) add("forum-secret")
        }
    }

    private fun isHttps(url: String): Boolean =
        runCatching { URI(url) }.getOrNull()?.let { it.scheme == "https" && it.host != null && it.query == null } == true

    private fun isOwnerAndName(repo: String): Boolean {
        val parts = repo.split('/')
        return parts.size == 2 && parts.all { it.isNotBlank() }
    }
}
