UPDATE bug_reports
SET triaged = FALSE, answer_triaged = TRUE, question_asked = FALSE, invalid_triages = 0, attempts = 0,
    next_attempt_at = ?
WHERE id = ? AND question_asked
