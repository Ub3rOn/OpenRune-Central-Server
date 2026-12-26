UPDATE dodian.news SET title = ?, body = ?, updated_at = now() WHERE id = ? RETURNING title
