SELECT 1 AS hit
FROM realms
WHERE save_prefix = ?
UNION ALL
SELECT 1
FROM information_schema.schemata
WHERE starts_with(schema_name, ? || '_')
LIMIT 1
