-- Stats are per save schema. Only the schemas of the target world's realm count: a realm with a
-- save prefix owns the schemas named <prefix>_<world type> (the key starts with a letter, which
-- tells realm2_main apart from realm2_2_main), a realm without one owns the rest.
SELECT COALESCE(SUM(s.base_level), 0)::int AS total_level
FROM stats_all s
INNER JOIN account_characters c ON c.id = s.character_id
INNER JOIN worlds w ON w.world_id = ?
INNER JOIN realms r ON r.realm_id = w.realm_id
WHERE s.character_id = ?
  AND c.account_id = ?
  AND CASE
      WHEN r.save_prefix IS NOT NULL THEN s.world_type ~ ('^' || r.save_prefix || '_[a-z]')
      ELSE NOT EXISTS (
          SELECT 1 FROM realms o
          WHERE o.save_prefix IS NOT NULL AND s.world_type ~ ('^' || o.save_prefix || '_[a-z]')
      )
  END
