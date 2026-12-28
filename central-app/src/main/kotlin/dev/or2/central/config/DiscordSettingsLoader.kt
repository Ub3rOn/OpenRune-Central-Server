package dev.or2.central.config

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import org.slf4j.LoggerFactory
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.error.MarkedYAMLException

private val log = LoggerFactory.getLogger("dev.or2.central.config.discord")

internal const val DISCORD_SETTINGS_FILE_NAME = "discord-settings.yml"

internal data class DiscordSettingsFile(
    val botToken: String = "",
    val guildId: Long = 0L,
    val bugs: BugTrackerConfig = BugTrackerConfig(),
    val hasBugsSection: Boolean = false,
) {
    /** The missing or invalid keys the bug tracker needs, empty without a bugs section. */
    fun invalidBugKeys(): List<String> = buildList {
        if (!hasBugsSection) return@buildList
        if (botToken.isBlank()) add("bot-token")
        if (guildId == 0L) add("guild-id")
        bugs.invalidKeys().mapTo(this) { "bugs.$it" }
    }

    override fun toString(): String = "DiscordSettingsFile(guildId=$guildId)"
}

internal fun loadDiscordSettingsFile(): DiscordSettingsFile {
    val path = resolveDiscordSettingsPath() ?: return DiscordSettingsFile()
    return loadDiscordSettingsFile(path)
}

internal fun loadDiscordSettingsFile(path: Path): DiscordSettingsFile =
    runCatching { parseDiscordSettingsFile(path) }
        .onSuccess { settings ->
            log.info("Loaded Discord settings from {}", path.toAbsolutePath().normalize())
            val invalid = settings.invalidBugKeys()
            if (invalid.isNotEmpty()) {
                log.warn("Bug tracker settings incomplete, missing or invalid: {}", invalid.joinToString())
            }
        }
        .getOrElse { error ->
            log.warn("Failed to load {}: {}", path.toAbsolutePath().normalize(), describeLoadFailure(error))
            DiscordSettingsFile()
        }

/** YAML error messages quote the offending line, which can hold a token. */
internal fun describeLoadFailure(error: Throwable): String {
    val mark = (error as? MarkedYAMLException)?.problemMark
    val name = error.javaClass.simpleName
    return if (mark == null) name else "$name at line ${mark.line + 1}"
}

internal fun parseDiscordSettingsFile(path: Path): DiscordSettingsFile {
    val raw =
        Files.newInputStream(path).use { ins ->
            Yaml().load<Any?>(ins)
        }
    val flat = flattenYamlNode(raw)
    return DiscordSettingsFile(
        botToken = flat.stringValue("bot-token"),
        guildId = flat.longValue("guild-id"),
        bugs =
            BugTrackerConfig(
                channelId = flat.longValue("bugs.channel-id"),
                githubRepo = flat.stringValue("bugs.github-repo"),
                githubToken = flat.stringValue("bugs.github-token"),
                modelUrl = flat.stringValue("bugs.model-url"),
                modelName = flat.stringValue("bugs.model-name"),
                modelKey = flat.stringValue("bugs.model-key"),
                forumUrl = flat.stringValue("bugs.forum-url"),
                forumSecret = flat.stringValue("bugs.forum-secret"),
            ),
        hasBugsSection = (raw as? Map<*, *>)?.containsKey("bugs") == true,
    )
}

private fun Map<String, String>.stringValue(key: String): String = this[key]?.trim().orEmpty()

private fun Map<String, String>.longValue(key: String): Long = this[key]?.trim()?.toLongOrNull() ?: 0L

private fun resolveDiscordSettingsPath(): Path? {
    System.getenv("OPENRUNE_DISCORD_SETTINGS")?.trim()?.takeIf { it.isNotEmpty() }?.let { explicit ->
        val path = Paths.get(explicit)
        if (Files.isRegularFile(path)) {
            return path
        }
        log.warn("OPENRUNE_DISCORD_SETTINGS points to missing file: {}", explicit)
    }

    val cwdYaml = Paths.get(DISCORD_SETTINGS_FILE_NAME)
    if (Files.isRegularFile(cwdYaml)) {
        return cwdYaml
    }

    jarSiblingDirectory()?.resolve(DISCORD_SETTINGS_FILE_NAME)?.takeIf { Files.isRegularFile(it) }?.let { return it }

    return null
}

private fun jarSiblingDirectory(): Path? {
    val codeSource = DiscordSettingsLoader::class.java.protectionDomain?.codeSource?.location ?: return null
    if (codeSource.protocol != "file") {
        return null
    }
    val path = Paths.get(codeSource.toURI())
    return if (Files.isRegularFile(path)) path.parent else path
}

private fun flattenYamlNode(node: Any?, prefix: String = ""): Map<String, String> {
    val result = linkedMapOf<String, String>()
    when (node) {
        is Map<*, *> ->
            for ((k, v) in node) {
                val key = k?.toString() ?: continue
                val path = if (prefix.isEmpty()) key else "$prefix.$key"
                when (v) {
                    is Map<*, *> -> result.putAll(flattenYamlNode(v, path))
                    else -> result[path] = v?.toString().orEmpty()
                }
            }
        null -> Unit
        else -> if (prefix.isNotEmpty()) result[prefix] = node.toString()
    }
    return result
}

internal object DiscordSettingsLoader
