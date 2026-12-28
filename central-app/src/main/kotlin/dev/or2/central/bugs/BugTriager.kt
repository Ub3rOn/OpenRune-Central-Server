package dev.or2.central.bugs

interface BugTriager {
    fun triage(title: String, text: String, open: List<BugIssue>): Triage
}

class TriagerUnavailable(message: String) : Exception(message)

class InvalidTriage(message: String) : Exception(message)
