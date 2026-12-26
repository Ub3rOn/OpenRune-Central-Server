-- Roles dropped from the forum mapping that still have to be taken away in Discord.

ALTER TABLE account_discord_roles ADD COLUMN IF NOT EXISTS strip_roles TEXT[] NOT NULL DEFAULT '{}';
