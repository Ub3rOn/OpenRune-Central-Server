package dev.or2.central.config

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import java.nio.file.Path
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.slf4j.LoggerFactory

class BugTrackerConfigTest {
    @TempDir lateinit var dir: Path

    private val bugsSection =
        """
        bugs:
          channel-id: 1234567890123456789
          github-repo: "owner/repo"
          github-token: "tok-1"
          model-url: "http://model.example/v1"
          model-name: "some-model"
          model-key: "key-1"
        """.trimIndent()

    private val forumLines = "\n  forum-url: \"https://forum.example/board\"\n  forum-secret: \"forum-1\""

    @Test
    fun `reads the forum, which is optional but not half`() {
        val bugs = parse(bugsSection + forumLines).bugs

        assertEquals("https://forum.example/board", bugs.forumUrl)
        assertEquals("forum-1", bugs.forumSecret)
        assertTrue(bugs.forumEnabled)
        assertFalse("forum-1" in bugs.toString())
        assertFalse(parse(bugsSection).bugs.forumEnabled)
        assertEquals(emptyList(), warningsFor("$botSettings$bugsSection$forumLines"))
        assertTrue(warningsFor("$botSettings$bugsSection\n  forum-secret: x").single().endsWith("bugs.forum-url"))
        val insecure = "$botSettings$bugsSection${forumLines.replace("https", "http")}"
        assertTrue(warningsFor(insecure).single().endsWith("bugs.forum-url"))
        assertFalse(parse(insecure).bugs.forumEnabled)
    }

    private fun parse(yaml: String): DiscordSettingsFile {
        val path = dir.resolve(DISCORD_SETTINGS_FILE_NAME)
        path.writeText(yaml)
        return parseDiscordSettingsFile(path)
    }

    @Test
    fun `reads the bugs section`() {
        val bugs = parse(bugsSection).bugs

        assertEquals(1234567890123456789L, bugs.channelId)
        assertEquals("owner/repo", bugs.githubRepo)
        assertEquals("tok-1", bugs.githubToken)
        assertEquals("http://model.example/v1", bugs.modelUrl)
        assertEquals("some-model", bugs.modelName)
        assertEquals("key-1", bugs.modelKey)
        assertTrue(bugs.enabled)
        assertTrue(bugs.triageEnabled)
    }

    @Test
    fun `file without a bugs section is disabled`() {
        val config = parse("bot-token: \"bot-1\"\nguild-id: 42\n")

        assertFalse(config.bugs.enabled)
        assertFalse(config.bugs.triageEnabled)
        assertEquals("bot-1", config.botToken)
        assertEquals(42L, config.guildId)
    }

    @Test
    fun `needs channel, repo and token`() {
        assertTrue(BugTrackerConfig(1, "owner/repo", "tok-1").enabled)
        assertFalse(BugTrackerConfig(githubRepo = "owner/repo", githubToken = "tok-1").enabled)
        assertFalse(BugTrackerConfig(channelId = 1, githubToken = "tok-1").enabled)
        assertFalse(BugTrackerConfig(channelId = 1, githubRepo = "owner/repo").enabled)
        for (repo in listOf("no-slash", "/repo", "owner/", "owner/repo/extra")) {
            assertFalse(BugTrackerConfig(1, repo, "tok-1").enabled, repo)
        }
    }

    @Test
    fun `model url and name are optional`() {
        val config = BugTrackerConfig(1, "owner/repo", "tok-1")

        assertTrue(config.enabled)
        assertFalse(config.triageEnabled)
        assertFalse(BugTrackerConfig(modelUrl = "http://model.example/v1").triageEnabled)
        assertFalse(BugTrackerConfig(modelName = "some-model").triageEnabled)
    }

    @Test
    fun `toString hides secrets`() {
        val file = parse("bot-token: \"bot-1\"\n$bugsSection")
        val runtime = DiscordRuntimeConfig(file.botToken, file.guildId, file.bugs)

        for (text in listOf(file.bugs.toString(), file.toString(), runtime.toString())) {
            for (secret in listOf("bot-1", "tok-1", "key-1")) {
                assertFalse(secret in text, text)
            }
        }
    }

    @Test
    fun `load failure description leaves out the file contents`() {
        val error = runCatching { parse("bugs:\n  github-token: \"tok-1\n") }.exceptionOrNull()!!

        val description = describeLoadFailure(error)

        assertFalse("tok-1" in description, description)
        assertTrue("line" in description, description)
    }

    private fun warningsFor(yaml: String): List<String> {
        val path = dir.resolve(DISCORD_SETTINGS_FILE_NAME)
        path.writeText(yaml)
        val logger = LoggerFactory.getLogger("dev.or2.central.config.discord") as Logger
        val logs = ListAppender<ILoggingEvent>().apply { start() }
        logger.isAdditive = false
        logger.addAppender(logs)
        try {
            loadDiscordSettingsFile(path)
        } finally {
            logger.detachAppender(logs)
            logger.isAdditive = true
        }
        return logs.list.filter { it.level == Level.WARN }.map { it.formattedMessage }
    }

    private val botSettings = "bot-token: \"bot-1\"\nguild-id: 42\n"

    @Test
    fun `an incomplete bugs section names the keys but no values`() {
        val yaml =
            """
            bot-token: ""
            bugs:
              channel-id: "my-channel"
              github-repo: "just-a-name"
              model-url: "http://model.example/v1"
            """.trimIndent()

        val warning = warningsFor(yaml).single()

        assertTrue(
            warning.endsWith(
                "bot-token, guild-id, bugs.channel-id, bugs.github-repo, bugs.github-token, bugs.model-name",
            ),
            warning,
        )
        for (value in listOf("my-channel", "just-a-name", "model.example")) assertFalse(value in warning, warning)
    }

    @Test
    fun `an empty bugs section is incomplete`() {
        assertTrue(
            warningsFor("${botSettings}bugs:\n").single()
                .endsWith("bugs.channel-id, bugs.github-repo, bugs.github-token"),
        )
        assertTrue("bugs.model-url" in warningsFor("$botSettings$bugsSection".replace("  model-url", "  other")).single())
    }

    @Test
    fun `a complete or missing bugs section logs no warning`() {
        assertEquals(emptyList(), warningsFor(botSettings))
        assertEquals(emptyList(), warningsFor("guild-id: 0\n"))
        assertEquals(emptyList(), warningsFor("$botSettings$bugsSection"))
        val withoutModel = bugsSection.lines().filterNot { "model" in it }.joinToString("\n")
        assertEquals(emptyList(), warningsFor("$botSettings$withoutModel"))
    }
}
