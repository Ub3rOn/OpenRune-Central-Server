-- One Discord account per game account. Existing duplicates keep their link on the lowest account id.

DO $$
DECLARE
    cleared INTEGER;
BEGIN
    UPDATE accounts a SET discord_id = NULL
    WHERE a.discord_id <> ''
      AND a.id > (SELECT MIN(b.id) FROM accounts b WHERE b.discord_id = a.discord_id);
    GET DIAGNOSTICS cleared = ROW_COUNT;
    -- A warning, because the migrator silences notices.
    IF cleared > 0 THEN
        RAISE WARNING 'Removed % duplicate Discord link(s)', cleared;
    END IF;
END $$;

DROP INDEX IF EXISTS idx_accounts_discord_id;
CREATE UNIQUE INDEX IF NOT EXISTS uq_accounts_discord_id
    ON accounts (discord_id)
    WHERE discord_id IS NOT NULL AND discord_id <> '';
