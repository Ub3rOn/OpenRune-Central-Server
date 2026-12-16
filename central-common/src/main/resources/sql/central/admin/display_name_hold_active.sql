SELECT 1
FROM display_name_holds
WHERE lower(trim(held_name)) = lower(trim(?))
  AND release_at > CURRENT_TIMESTAMP
  AND source_character_id IS DISTINCT FROM ?
LIMIT 1
