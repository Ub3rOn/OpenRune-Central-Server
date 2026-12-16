UPDATE worlds
SET flags = ?, host = ?, activity = ?, location = ?, sort_order = ?, enabled = ?, max_players = ?, realm_id = ?,
    login_restrictions_enabled = ?, login_min_total_level = ?, login_min_rights_token = ?,
    login_gate_min_level_enabled = ?, login_gate_rights_enabled = ?, login_gate_whitelist_enabled = ?
WHERE world_id = ?
