SELECT s.account_id, s.last_seen_at, s.expires_at, a.account_name AS username, a.rights
FROM admin_sessions s
JOIN accounts a ON a.id = s.account_id
WHERE s.token_sha256 = ?
