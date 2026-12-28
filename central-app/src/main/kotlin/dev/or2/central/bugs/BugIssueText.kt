package dev.or2.central.bugs

object BugIssueText {
    /** GitHub refuses issues over 65536 characters. */
    private const val BODY_LIMIT = 60_000
    private const val SUMMARY = "**Summary (Qwen):** "
    private const val DUPLICATES = "**Possible duplicate of:** "
    private const val REPORTER = "**Reporter:** "
    private val BACKTICK_RUN = Regex("`+")
    private val WHITESPACE = Regex("(?U)\\s+")
    private val INLINE_MARKUP = Regex("[`*_~]")

    fun marker(source: String, sourceId: String): String = "<!-- bug-source: $source:$sourceId -->"

    fun hasMarker(issueBody: String, marker: String): Boolean =
        issueBody.lineSequence().first().trimEnd() == marker

    fun body(report: BugReport, triage: Triage?): String = buildString {
        appendLine(marker(report.source, report.sourceId))
        appendLine()
        if (triage != null) append(findings(triage))
        appendLine("$REPORTER${plain(report.reporterName)} · ${report.url}")
        appendLine()
        appendLine("**Original report:**")
        append(comment(report.body, report.attachments))
    }

    /** Replaces only what the model wrote above the reporter, so notes of the owner stay. */
    fun withTriage(body: String, triage: Triage): String {
        val lines = body.lines()
        val reporter = lines.indexOfFirst { it.startsWith(REPORTER) }
        if (reporter < 0) return body
        val above = lines.take(reporter).filterNot { it.startsWith(SUMMARY) || it.startsWith(DUPLICATES) }
        return (above + findings(triage).trimEnd().lines() + lines.drop(reporter)).joinToString("\n")
    }

    private fun findings(triage: Triage): String = buildString {
        appendLine("$SUMMARY${plain(triage.summary)}")
        if (triage.duplicates.isNotEmpty()) appendLine("$DUPLICATES${triage.duplicates.joinToString { "#$it" }}")
    }

    /** Returns [body] itself when it already has [followUp], and null when it does not fit. */
    fun withFollowUp(body: String, followUp: FollowUp): String? {
        val addition =
            "**Added by the reporter:** <!-- follow-up ${followUp.id} -->\n" +
                comment(followUp.text, followUp.attachments)
        if (addition in body.replace("\r\n", "\n")) return body
        return "$body\n\n$addition".takeIf { it.length <= BODY_LIMIT }
    }

    fun comment(text: String, attachments: Int): String = buildString {
        val longestRun = BACKTICK_RUN.findAll(text).maxOfOrNull { it.value.length } ?: 0
        val fence = "`".repeat(maxOf(3, longestRun + 1))
        appendLine(fence)
        appendLine(text.ifBlank { "(no text)" })
        append(fence)
        if (attachments > 0) {
            val noun = if (attachments == 1) "attachment" else "attachments"
            append("\nHas $attachments $noun, see the post.")
        }
    }

    /** Makes untrusted text safe to place in Markdown outside a code block. */
    fun plain(text: String): String =
        text.replace(WHITESPACE, " ")
            .trim()
            .replace("\\", "\\\\")
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace("[", "\\[")
            .replace("@", "@\u200B")
            .replace(INLINE_MARKUP) { "\\${it.value}" }
}
