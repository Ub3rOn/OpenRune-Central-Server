-- Each realm keeps its own player saves: schema = world-type key when save_prefix is NULL,
-- otherwise save_prefix || '_' || key. Existing realms stay NULL so their saves stay where they are.

ALTER TABLE realms ADD COLUMN IF NOT EXISTS save_prefix TEXT NULL
    CONSTRAINT realms_save_prefix_format CHECK (save_prefix ~ '^[a-z][a-z0-9_]{0,30}$')
    CONSTRAINT realms_save_prefix_unique UNIQUE;
