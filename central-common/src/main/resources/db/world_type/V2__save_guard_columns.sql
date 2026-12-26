/* Public migrations V32 and V33 only altered the save schemas that existed when they ran; this gives
   schemas created later the same columns. */

ALTER TABLE character_progress ADD COLUMN IF NOT EXISTS save_version BIGINT NOT NULL DEFAULT 0;
ALTER TABLE character_progress ADD COLUMN IF NOT EXISTS last_online_save_at TIMESTAMPTZ;
