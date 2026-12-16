SELECT id, world_id, created_at, last_seen_at
FROM sessions
WHERE account_id = ?
ORDER BY last_seen_at DESC NULLS LAST, id DESC
LIMIT 100
