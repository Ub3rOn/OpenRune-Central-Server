INSERT INTO account_discord_roles (account_id, wanted, managed)
VALUES (?, ?, ?)
ON CONFLICT (account_id) DO UPDATE SET
    wanted = EXCLUDED.wanted,
    managed = EXCLUDED.managed,
    strip_roles = ARRAY(
        SELECT unnest(account_discord_roles.strip_roles)
        UNION
        (SELECT unnest(account_discord_roles.managed) EXCEPT SELECT unnest(EXCLUDED.managed))
    ),
    updated_at = CURRENT_TIMESTAMP
