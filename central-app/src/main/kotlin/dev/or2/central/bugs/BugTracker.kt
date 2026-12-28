package dev.or2.central.bugs

import java.time.Instant

interface BugTracker {
    /** Searches the newest 100 issues, open and closed. */
    fun findByMarker(marker: String): Int?

    fun create(title: String, body: String, labels: Set<String>): Int

    fun get(number: Int): BugIssue

    fun update(number: Int, title: String, body: String, labels: Set<String>)

    fun comment(number: Int, text: String)

    fun open(limit: Int): List<BugIssue>

    fun changedSince(since: Instant): List<BugIssue>
}

class BugTrackerException(message: String) : Exception(message)
