package dev.or2.central.bugs

data class BugReport(
    val source: String,
    val sourceId: String,
    val url: String,
    val reporterId: String,
    val reporterName: String,
    val title: String,
    val body: String,
    val attachments: Int,
)

enum class BugPart(val label: String) {
    GAME("game"),
    WEBSITE("website"),
    CENTRAL("central"),
    LAUNCHER("launcher"),
    UNKNOWN("unknown"),
}

enum class BugSeverity(val label: String) {
    CRITICAL("severity: critical"),
    HIGH("severity: high"),
    NORMAL("severity: normal"),
    LOW("severity: low"),
}

data class Triage(
    val part: BugPart,
    val severity: BugSeverity,
    val title: String,
    val summary: String,
    val duplicates: List<Int>,
)

data class BugIssue(
    val number: Int,
    val title: String,
    val body: String,
    val labels: Set<String>,
    val closed: Boolean,
    val stateReason: String?,
)
