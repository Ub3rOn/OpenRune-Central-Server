SELECT p.id, p.title, p.description, p.status, l.status AS effective_status,
       p.closes_at, p.opened_at, p.closed_at, p.created_at, p.updated_at,
       (SELECT count(*)::int FROM dodian.poll_votes v WHERE v.poll_id = p.id) AS votes,
       (SELECT count(*)::int FROM dodian.poll_questions q WHERE q.poll_id = p.id) AS questions
FROM dodian.polls p
LEFT JOIN dodian.poll_list l ON l.id = p.id
ORDER BY p.id DESC
