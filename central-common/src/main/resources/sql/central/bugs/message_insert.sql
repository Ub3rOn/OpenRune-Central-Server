INSERT INTO bug_messages (report_id, target, source_message_id, body, attachments, next_attempt_at)
VALUES (?, ?, ?, ?, ?, ?)
ON CONFLICT (report_id, source_message_id) DO NOTHING
