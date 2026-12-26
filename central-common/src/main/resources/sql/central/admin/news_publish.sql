UPDATE dodian.news
SET status = 'published', updated_at = now(),
    published_at = coalesce(?::timestamptz, CASE WHEN status = 'published' THEN published_at END, now())
WHERE id = ?
RETURNING title
