-- A character has one progress row per realm it played: show the latest, but online on any of them.
SELECT c.id, c.display_name, p.level AS plane, p.world_id, p.last_login, o.online_central_world_id
FROM account_characters c
LEFT JOIN LATERAL (
    SELECT level, world_id, last_login FROM progress_all
    WHERE character_id = c.id
    ORDER BY last_login DESC NULLS LAST
    LIMIT 1
) p ON TRUE
LEFT JOIN LATERAL (
    SELECT online_central_world_id FROM progress_all
    WHERE character_id = c.id AND online_central_world_id IS NOT NULL
    LIMIT 1
) o ON TRUE
WHERE c.account_id = ?
ORDER BY c.id ASC
