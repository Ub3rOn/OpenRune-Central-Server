UPDATE accounts
SET password_hash = ?,
    updated_at = CURRENT_TIMESTAMP
WHERE id = ?
