INSERT INTO bug_reports
    (source, source_id, url, reporter_id, reporter_name, title, body, attachments, next_attempt_at, created_at)
VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
ON CONFLICT (source, source_id) DO NOTHING
