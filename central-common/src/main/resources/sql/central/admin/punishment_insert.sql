INSERT INTO punishments (
    scope, account_id, character_id, kind, issued_at, expires_at,
    reason, private_notes, public_notes, issued_by, status
) VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP, ?, ?, NULLIF(?, ''), NULLIF(?, ''), ?, 'active')
RETURNING id, scope, character_id, kind, issued_at, expires_at, reason, issued_by, status
