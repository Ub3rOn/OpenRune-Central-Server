SELECT COUNT(*)::bigint AS c
FROM accounts
WHERE 'OWNER' = ANY (string_to_array(upper(replace(rights, ' ', '')), ','))
