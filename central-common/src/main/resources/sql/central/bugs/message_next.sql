SELECT m.id, m.report_id, m.target, m.body, m.attachments, m.attempts, r.source, r.source_id, r.issue_number
FROM bug_messages m
JOIN bug_reports r ON r.id = m.report_id
WHERE r.issue_number IS NOT NULL
  AND m.done_at IS NULL
  AND m.attempts < CASE m.target WHEN 'issue' THEN ? ELSE ? END
  AND m.next_attempt_at <= ?
  AND NOT EXISTS (
      SELECT 1 FROM bug_messages earlier
      WHERE earlier.report_id = m.report_id AND earlier.target = m.target AND earlier.id < m.id
        AND earlier.done_at IS NULL
        AND earlier.attempts < CASE earlier.target WHEN 'issue' THEN ? ELSE ? END
  )
ORDER BY m.id
LIMIT 1
