SELECT id, world_id, to_timestamp(created_at / 1000.0) AS created_at, to_timestamp(last_seen_at / 1000.0) AS last_seen_at
FROM sessions
WHERE account_id = ?
ORDER BY sessions.last_seen_at DESC, id DESC
LIMIT 100
