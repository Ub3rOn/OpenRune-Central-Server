UPDATE dodian.polls SET status = ?::text, updated_at = now(),
    opened_at = CASE WHEN ?::text = 'open' THEN coalesce(opened_at, now())
                     WHEN ?::text = 'draft' THEN NULL
                     ELSE opened_at END,
    closed_at = CASE WHEN ?::text = 'closed' THEN now() ELSE NULL END
WHERE id = ?
