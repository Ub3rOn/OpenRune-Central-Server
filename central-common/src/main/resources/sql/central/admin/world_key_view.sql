SELECT encode(world_key_sha256, 'hex') AS key_hash, world_key_plain
FROM worlds
WHERE world_id = ?
