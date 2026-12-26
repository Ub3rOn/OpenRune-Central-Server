SELECT a.id, a.account_name AS username, a.password_hash, a.rights, a.forum_user_id
FROM accounts a
WHERE a.id = ?
FOR UPDATE
