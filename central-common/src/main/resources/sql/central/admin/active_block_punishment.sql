SELECT 1 AS hit
FROM punishments
WHERE scope = 'account'
  AND account_id = ?
  AND status = 'active'
  AND kind IN ('ban', 'temp_ban', 'locked')
  AND (expires_at IS NULL OR expires_at > CURRENT_TIMESTAMP)
LIMIT 1
