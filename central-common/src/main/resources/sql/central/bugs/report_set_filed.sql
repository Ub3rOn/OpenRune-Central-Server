UPDATE bug_reports SET issue_number = ?, filed_at = ?, attempts = 0, next_attempt_at = ?
WHERE id = ? AND issue_number IS NULL
