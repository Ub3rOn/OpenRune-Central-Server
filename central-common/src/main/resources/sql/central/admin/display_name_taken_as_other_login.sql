SELECT 1 AS taken
FROM accounts a
WHERE lower(trim(a.account_name)) = lower(trim(?))
  AND a.id <> ?
LIMIT 1
