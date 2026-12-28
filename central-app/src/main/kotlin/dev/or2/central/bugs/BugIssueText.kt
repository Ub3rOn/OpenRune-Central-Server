package dev.or2.central.bugs

object BugIssueText {
    private val BACKTICK_RUN = Regex("`+")
    private val WHITESPACE = Regex("(?U)\\s+")
    private val INLINE_MARKUP = Regex("[`*_~]")

    fun marker(source: String, sourceId: String): String = "<!-- bug-source: $source:$sourceId -->"

    fun hasMarker(issueBody: String, marker: String): Boolean =
        issueBody.lineSequence().first().trimEnd() == marker

    fun body(report: BugReport, triage: Triage?): String = buildString {
        appendLine(marker(report.source, report.sourceId))
        appendLine()
        if (triage != null) {
            appendLine("**Summary (Qwen):** ${plain(triage.summary)}")
            if (triage.duplicates.isNotEmpty()) {
                val numbers = triage.duplicates.joinToString { "#$it" }
                appendLine("**Possible duplicate of:** $numbers")
            }
        }
        appendLine("**Reporter:** ${plain(report.reporterName)} · ${report.url}")
        appendLine()
        appendLine("**Original report:**")
        append(comment(report.body, report.attachments))
    }

    fun comment(text: String, attachments: Int): String = buildString {
        val longestRun = BACKTICK_RUN.findAll(text).maxOfOrNull { it.value.length } ?: 0
        val fence = "`".repeat(maxOf(3, longestRun + 1))
        appendLine(fence)
        appendLine(text.ifBlank { "(no text)" })
        append(fence)
        if (attachments > 0) {
            val noun = if (attachments == 1) "attachment" else "attachments"
            append("\nHas $attachments $noun, see the Discord post.")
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
