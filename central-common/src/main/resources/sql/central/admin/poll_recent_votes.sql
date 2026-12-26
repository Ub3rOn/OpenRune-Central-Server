SELECT voter_name, account_id, world, voted_at FROM dodian.poll_votes
WHERE poll_id = ? ORDER BY voted_at DESC, id DESC LIMIT 50
