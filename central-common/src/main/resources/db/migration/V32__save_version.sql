/* A save's version rises with every write, from the game server and from an admin edit. The game
   server writes only while the version still matches what it loaded, so an older in-memory save can
   never overwrite an edit made while the player looked offline. Added to every mode's schema. */
DO $save_version$
DECLARE
    progress RECORD;
BEGIN
    FOR progress IN
        SELECT table_schema FROM information_schema.tables WHERE table_name = 'character_progress' AND table_type = 'BASE TABLE'
    LOOP
        EXECUTE format(
            'ALTER TABLE %I.character_progress ADD COLUMN IF NOT EXISTS save_version BIGINT NOT NULL DEFAULT 0',
            progress.table_schema
        );
    END LOOP;
END
$save_version$;
