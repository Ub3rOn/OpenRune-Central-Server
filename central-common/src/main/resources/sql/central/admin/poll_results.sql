SELECT q.id AS question_id, q.position AS question_position, q.text AS question_text,
       r.option_id, r.option_position, r.option_text, r.votes
FROM dodian.poll_questions q
JOIN dodian.poll_results r ON r.question_id = q.id
WHERE q.poll_id = ?
ORDER BY q.position, r.option_position
