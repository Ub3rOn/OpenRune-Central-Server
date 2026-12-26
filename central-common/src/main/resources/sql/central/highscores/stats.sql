SELECT s.world_type, s.character_id, s.stat_id, s.base_level, s.fine_xp,
       c.display_name, c.created_at, a.rights
FROM public.stats_all s
JOIN account_characters c ON c.id = s.character_id
JOIN accounts a ON a.id = c.account_id
WHERE s.world_type = ANY (?)
  AND btrim(COALESCE(c.display_name, '')) <> ''
  AND NOT EXISTS (
      SELECT 1
      FROM punishments p
      WHERE p.status = 'active'
        AND p.kind IN ('ban', 'temp_ban', 'locked')
        AND (p.expires_at IS NULL OR p.expires_at > CURRENT_TIMESTAMP)
        AND ((p.scope = 'account' AND p.account_id = a.id) OR (p.scope = 'character' AND p.character_id = c.id))
  )
