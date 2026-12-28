package dev.or2.central.bugs

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class BugIssueTextTest {
    private val url = "https://discord.example/channels/1/123"

    private fun report(
        body: String = "The banker does nothing.",
        attachments: Int = 0,
        reporterName: String = "Tester",
    ) = BugReport("discord", "123", url, "42", reporterName, "Banker", body, attachments)

    private fun triage(summary: String = "The banker is broken.", duplicates: List<Int> = listOf(17)) =
        Triage(BugPart.GAME, BugSeverity.NORMAL, "Banker", summary, duplicates)

    @Test
    fun `labels are the agreed ones`() {
        assertEquals(
            listOf("game", "website", "central", "launcher", "unknown"),
            BugPart.entries.map { it.label },
        )
        assertEquals(
            listOf("severity: critical", "severity: high", "severity: normal", "severity: low"),
            BugSeverity.entries.map { it.label },
        )
    }

    @Test
    fun `marker is the first line and only counts there`() {
        val own = BugIssueText.marker("discord", "123")
        val forged = BugIssueText.marker("discord", "999")
        val body = BugIssueText.body(report(body = forged, reporterName = forged), triage(forged))

        assertEquals("<!-- bug-source: discord:123 -->", own)
        assertEquals(own, body.lineSequence().first())
        assertTrue(BugIssueText.hasMarker(body, own))
        assertTrue(BugIssueText.hasMarker(body.replace("\n", "\r\n"), own))
        assertFalse(BugIssueText.hasMarker(body, forged))
        assertFalse(BugIssueText.hasMarker("", own))
    }

    @Test
    fun `report text cannot leave its code block`() {
        val text = "```\nthree\n````\n@everyone"

        val body = BugIssueText.body(report(body = text), null)

        assertTrue("\n`````\n$text\n`````" in body, body)
        assertEquals("```\nplain\n```", BugIssueText.comment("plain", 0))
        assertEquals("`````\n$text\n`````", BugIssueText.comment(text, 0))
    }

    @Test
    fun `body shows the triage`() {
        val body = BugIssueText.body(report(), triage(duplicates = listOf(17, 23)))

        assertEquals(
            """
            <!-- bug-source: discord:123 -->

            **Summary (Qwen):** The banker is broken.
            **Possible duplicate of:** #17, #23
            **Reporter:** Tester · $url

            **Original report:**
            ```
            The banker does nothing.
            ```
            """.trimIndent(),
            body,
        )
    }

    @Test
    fun `body without a triage or duplicates leaves those lines out`() {
        val untriaged = BugIssueText.body(report(), null)
        val unique = BugIssueText.body(report(), triage(duplicates = emptyList()))

        assertFalse("Summary" in untriaged, untriaged)
        assertFalse("duplicate" in untriaged, untriaged)
        assertTrue("**Reporter:** Tester · $url" in untriaged, untriaged)
        assertTrue("**Original report:**" in untriaged, untriaged)
        assertTrue("**Summary (Qwen):**" in unique, unique)
        assertFalse("duplicate" in unique, unique)
    }

    @Test
    fun `screenshot only`() {
        val body = BugIssueText.body(report(body = "", attachments = 1), null)

        assertTrue("(no text)" in body, body)
        assertTrue(body.endsWith("\nHas 1 attachment, see the Discord post."), body)
        assertEquals(
            "```\n(no text)\n```\nHas 3 attachments, see the Discord post.",
            BugIssueText.comment("  \n", 3),
        )
    }

    @Test
    fun `plain disarms markup`() {
        assertEquals(
            "@\u200Beveryone \\[x](http://y) &lt;b>",
            BugIssueText.plain("@everyone\n[x](http://y) <b>"),
        )
        assertEquals("a b c", BugIssueText.plain(" a\r\n\r\nb\u2028\tc "))
        assertEquals("\\\\\\[x] &amp;#64;y", BugIssueText.plain("\\[x] &#64;y"))
    }

    @Test
    fun `summary and reporter name are disarmed`() {
        val body = BugIssueText.body(report(reporterName = "@a\n# b"), triage("@c\n<d>"))

        assertTrue("**Summary (Qwen):** @\u200Bc &lt;d>\n" in body, body)
        assertTrue("**Reporter:** @\u200Ba # b · $url" in body, body)
    }

    @Test
    fun `inline markup cannot span the header lines`() {
        val body = BugIssueText.body(report(reporterName = "a`b ~~c *d _e"), triage("f` ~~g *h _i"))

        assertTrue("**Summary (Qwen):** f\\` \\~\\~g \\*h \\_i\n" in body, body)
        assertTrue("**Reporter:** a\\`b \\~\\~c \\*d \\_e · $url" in body, body)
    }
}
