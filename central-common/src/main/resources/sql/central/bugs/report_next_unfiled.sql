SELECT r.id, r.source, r.source_id, r.url, r.reporter_id, r.reporter_name, r.title, r.body, r.attachments,
       r.issue_number, r.attempts, r.invalid_triages, r.answer_triaged, r.asked
FROM bug_reports r
WHERE r.issue_number IS NULL
  AND r.next_attempt_at <= ?
  AND (
      SELECT count(*) FROM bug_reports f
      WHERE f.source = r.source AND f.reporter_id = r.reporter_id AND f.filed_at > ?
  ) < ?
ORDER BY r.id
LIMIT 1
