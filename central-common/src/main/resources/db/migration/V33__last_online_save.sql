/* When the game server last saved a character while it was still online. A link drop makes Central
   clear the online markers of players who keep playing; this column survives that, so the admin
   panel can wait until such a player has either logged out or stopped being saved. */
DO $last_online_save$
DECLARE
    progress RECORD;
BEGIN
    FOR progress IN
        SELECT table_schema FROM information_schema.tables WHERE table_name = 'character_progress' AND table_type = 'BASE TABLE'
    LOOP
        EXECUTE format(
            'ALTER TABLE %I.character_progress ADD COLUMN IF NOT EXISTS last_online_save_at TIMESTAMPTZ',
            progress.table_schema
        );
    END LOOP;
END
$last_online_save$;
