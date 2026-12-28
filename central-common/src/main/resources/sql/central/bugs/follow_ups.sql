SELECT id, body, attachments FROM bug_messages WHERE report_id = ? AND source_message_id IS NOT NULL ORDER BY id
