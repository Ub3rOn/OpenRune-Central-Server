UPDATE worlds SET world_key_sha256 = decode(?, 'hex') WHERE world_id = ?
