INSERT INTO worlds (
    world_id, flags, host, activity, location, population, sort_order, enabled, max_players, world_key_sha256, world_key_plain, realm_id,
    login_restrictions_enabled, login_min_total_level, login_min_rights_token,
    login_gate_min_level_enabled, login_gate_rights_enabled, login_gate_whitelist_enabled
)
SELECT ?, flags, host, activity, location, population, sort_order, enabled, max_players, world_key_sha256, world_key_plain, realm_id,
       login_restrictions_enabled, login_min_total_level, login_min_rights_token,
       login_gate_min_level_enabled, login_gate_rights_enabled, login_gate_whitelist_enabled
FROM worlds
WHERE world_id = ?
