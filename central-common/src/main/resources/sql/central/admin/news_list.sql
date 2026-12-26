SELECT n.id, n.title, n.body, n.status, n.published_at, n.created_at, n.updated_at,
       coalesce(n.status = 'published' AND n.published_at > now(), FALSE) AS scheduled,
       coalesce(n.id = (SELECT id FROM dodian.news
                        WHERE status = 'published' AND published_at <= now()
                        ORDER BY published_at DESC, id DESC LIMIT 1), FALSE) AS on_welcome_screen
FROM dodian.news n
ORDER BY coalesce(n.published_at, n.created_at) DESC, n.id DESC
