DELETE FROM admin_sessions WHERE expires_at < ? OR last_seen_at < ?
