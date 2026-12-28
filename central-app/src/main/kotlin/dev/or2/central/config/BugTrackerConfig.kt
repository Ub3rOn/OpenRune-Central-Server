package dev.or2.central.config

class BugTrackerConfig(
    val channelId: Long = 0,
    val githubRepo: String = "",
    val githubToken: String = "",
    val modelUrl: String = "",
    val modelName: String = "",
    val modelKey: String = "",
) {
    val enabled: Boolean
        get() = channelId != 0L && isOwnerAndName(githubRepo) && githubToken.isNotBlank()

    val triageEnabled: Boolean
        get() = modelUrl.isNotBlank() && modelName.isNotBlank()

    /** The missing or invalid keys. The model is optional, half a model is not. */
    fun invalidKeys(): List<String> = buildList {
        if (channelId == 0L) add("channel-id")
        if (!isOwnerAndName(githubRepo)) add("github-repo")
        if (githubToken.isBlank()) add("github-token")
        if (modelUrl.isNotBlank() || modelName.isNotBlank() || modelKey.isNotBlank()) {
            if (modelUrl.isBlank()) add("model-url")
            if (modelName.isBlank()) add("model-name")
        }
    }

    private fun isOwnerAndName(repo: String): Boolean {
        val parts = repo.split('/')
        return parts.size == 2 && parts.all { it.isNotBlank() }
    }
}
