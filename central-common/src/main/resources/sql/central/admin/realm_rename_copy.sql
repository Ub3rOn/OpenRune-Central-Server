INSERT INTO realms (
    realm_id, name, description, login_message, login_broadcast, spawn_coord, respawn_coord,
    dev_mode, require_registration, auto_assign_display_names,
    player_xp_rate_in_hundreds, global_xp_rate_in_hundreds
)
SELECT ?, name || ' (renaming)', description, login_message, login_broadcast, spawn_coord, respawn_coord,
       dev_mode, require_registration, auto_assign_display_names,
       player_xp_rate_in_hundreds, global_xp_rate_in_hundreds
FROM realms
WHERE realm_id = ?
