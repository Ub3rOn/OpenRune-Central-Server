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

/** The bot only posts these fixed texts; the model picks which one, by [key]. */
enum class BugQuestion(val key: String, val text: String) {
    PART("part", "Does this happen in the game, on the website or in the launcher, and what exactly goes wrong?"),
    PLACE("where", "Where exactly does it happen? For example the place in the game or the page on the website."),
    STEPS("steps", "What did you do right before it happened?"),
    RESULT("result", "What happened, and what did you expect to happen instead?"),
}

data class Triage(
    val part: BugPart,
    val severity: BugSeverity,
    val title: String,
    val summary: String,
    val duplicates: List<Int>,
    val missing: List<BugQuestion> = emptyList(),
)

class FollowUp(val id: Int, val text: String, val attachments: Int)

data class BugIssue(
    val number: Int,
    val title: String,
    val body: String,
    val labels: Set<String>,
    val closed: Boolean,
    val stateReason: String?,
)
