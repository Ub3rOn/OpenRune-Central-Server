SELECT pg_notify('punishment_kick_events', json_build_object('account_id', ?::bigint, 'character_id', ?::integer)::text) AS sent
