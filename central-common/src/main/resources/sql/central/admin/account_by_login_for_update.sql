SELECT a.id, a.account_name AS username, a.password_hash, a.rights, a.forum_user_id
FROM accounts a
WHERE LOWER(a.account_name) = LOWER(?)
FOR UPDATE
