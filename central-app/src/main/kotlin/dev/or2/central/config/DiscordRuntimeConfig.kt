package dev.or2.central.config

data class DiscordRuntimeConfig(
    val botToken: String = "",
    val guildId: Long = 0L,
    val bugs: BugTrackerConfig = BugTrackerConfig(),
) {
    val enabled: Boolean
        get() = botToken.isNotBlank()

    override fun toString(): String = "DiscordRuntimeConfig(enabled=$enabled, guildId=$guildId)"
}

internal fun resolveDiscordRuntimeConfig(): DiscordRuntimeConfig {
    val settings = loadDiscordSettingsFile()
    return DiscordRuntimeConfig(
        botToken = settings.botToken,
        guildId = settings.guildId,
        bugs = settings.bugs,
    )
}
