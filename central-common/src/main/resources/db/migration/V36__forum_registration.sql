-- Accounts made through the forum. A NULL registration_state is an account from before registration.

ALTER TABLE accounts ADD COLUMN IF NOT EXISTS registration_state TEXT NULL
    CONSTRAINT accounts_registration_state CHECK (registration_state IN ('pending', 'active'));
ALTER TABLE accounts ADD COLUMN IF NOT EXISTS forum_user_id INTEGER NULL;

CREATE UNIQUE INDEX IF NOT EXISTS uq_accounts_forum_user_id
    ON accounts (forum_user_id)
    WHERE forum_user_id IS NOT NULL;
