SELECT w.world_id, w.flags, w.host, w.activity, w.location, w.sort_order, w.enabled, w.max_players,
       w.login_restrictions_enabled, w.login_min_total_level, w.login_min_rights_token,
       w.login_gate_min_level_enabled, w.login_gate_rights_enabled, w.login_gate_whitelist_enabled,
       (w.world_key_sha256 IS NOT NULL AND length(w.world_key_sha256) > 0) AS has_key,
       COALESCE(sc.cnt, 0) AS online_count,
       w.realm_id, r.name AS realm_name
FROM worlds w
JOIN realms r ON r.realm_id = w.realm_id
LEFT JOIN (SELECT world_id, COUNT(*) AS cnt FROM sessions GROUP BY world_id) sc ON sc.world_id = w.world_id
ORDER BY w.sort_order ASC, w.world_id ASC
