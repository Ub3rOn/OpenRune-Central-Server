UPDATE accounts SET password_hash = ?, updated_at = ?
WHERE id = ? AND password_hash IS DISTINCT FROM ?
