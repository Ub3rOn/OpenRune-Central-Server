UPDATE accounts
SET rights = ?,
    updated_at = CURRENT_TIMESTAMP
WHERE id = ?
