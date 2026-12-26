INSERT INTO accounts (account_name, password_hash, rights, email, registration_state, created_at, updated_at)
VALUES (?, ?, '', ?, 'pending', ?, ?)
ON CONFLICT ((lower(account_name))) DO NOTHING
RETURNING id
