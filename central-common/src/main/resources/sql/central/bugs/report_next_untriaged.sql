SELECT id, source, source_id, url, reporter_id, reporter_name, title, body, attachments,
       issue_number, attempts, invalid_triages, answer_triaged, asked
FROM bug_reports
WHERE issue_number IS NOT NULL AND NOT triaged AND next_attempt_at <= ?
ORDER BY id
LIMIT 1
