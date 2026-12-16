WITH prior AS (
    SELECT id, account_id, display_name AS old_dn
    FROM account_characters
    WHERE id = ? AND account_id = ?
    FOR UPDATE
),
upd AS (
    UPDATE account_characters ac
    SET previous_display_name = ac.display_name,
        display_name = ?,
        display_name_changed_at = ?
    FROM prior p
    WHERE ac.id = p.id AND ac.account_id = p.account_id
    RETURNING ac.id AS updated_id, p.old_dn AS old_dn
),
ins_hold AS (
    INSERT INTO display_name_holds (held_name, release_at, source_character_id)
    SELECT u.old_dn, CURRENT_TIMESTAMP + interval '35 days', u.updated_id
    FROM upd u
    WHERE u.old_dn IS NOT NULL
      AND btrim(u.old_dn) <> ''
      AND u.old_dn IS DISTINCT FROM ?
    ON CONFLICT ((lower(trim(held_name)))) WHERE btrim(held_name) <> '' DO UPDATE SET
        release_at = GREATEST(display_name_holds.release_at, EXCLUDED.release_at),
        source_character_id = EXCLUDED.source_character_id
    RETURNING 1
)
SELECT (SELECT updated_id FROM upd LIMIT 1) AS updated_id,
       (SELECT old_dn FROM upd LIMIT 1) AS old_name
