-- Discord roles the forum wants per account. applied_discord_id is the Discord user the roles were last given to.

CREATE TABLE IF NOT EXISTS account_discord_roles (
    account_id INTEGER PRIMARY KEY REFERENCES accounts(id) ON DELETE CASCADE,
    wanted TEXT[] NOT NULL DEFAULT '{}',
    managed TEXT[] NOT NULL DEFAULT '{}',
    applied_discord_id TEXT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);
