package dev.or2.central.config

data class DiscordRuntimeConfig(
    val botToken: String = "",
    val guildId: Long = 0L,
) {
    val enabled: Boolean
        get() = botToken.isNotBlank()
}

internal fun resolveDiscordRuntimeConfig(): DiscordRuntimeConfig {
    val settings = loadDiscordSettingsFile()
    return DiscordRuntimeConfig(
        botToken = settings.botToken,
        guildId = settings.guildId,
    )
}
