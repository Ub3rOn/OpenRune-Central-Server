DELETE FROM accounts
WHERE registration_state = 'pending'
  AND forum_user_id IS NULL
  AND created_at < ?
RETURNING id, account_name
