package dev.or2.central.config

import java.nio.file.Path
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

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
}
