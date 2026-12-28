UPDATE bug_reports
SET triaged = FALSE, answer_triaged = TRUE, invalid_triages = 0, attempts = 0, next_attempt_at = ?
WHERE id = ? AND question_asked AND NOT answer_triaged
