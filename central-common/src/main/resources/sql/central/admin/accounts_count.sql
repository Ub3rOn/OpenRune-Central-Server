SELECT COUNT(*)::bigint AS c
FROM accounts a
WHERE (?::text IS NULL OR a.account_name ILIKE ? ESCAPE '\')
