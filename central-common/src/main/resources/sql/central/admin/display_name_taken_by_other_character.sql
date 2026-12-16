SELECT 1 AS taken
FROM account_characters c
WHERE lower(c.display_name) = lower(?)
  AND c.id <> ?
LIMIT 1
