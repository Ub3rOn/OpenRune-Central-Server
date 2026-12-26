SELECT pg_notify('punishment_kick_events', json_build_object('account_id', (?::bigint)::text, 'character_id', 0)::text)
