UPDATE accounts SET registration_state = 'active', updated_at = ?
WHERE id = ? AND registration_state IS DISTINCT FROM 'active'
