UPDATE worlds SET world_key_sha256 = decode(?, 'hex'), world_key_plain = ? WHERE world_id = ?
