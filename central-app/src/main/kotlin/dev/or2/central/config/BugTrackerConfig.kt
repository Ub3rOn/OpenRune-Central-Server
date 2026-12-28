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

    private fun isOwnerAndName(repo: String): Boolean {
        val parts = repo.split('/')
        return parts.size == 2 && parts.all { it.isNotBlank() }
    }
}
