UPDATE accounts SET email = ?, updated_at = ?
WHERE id = ? AND email IS DISTINCT FROM ?
