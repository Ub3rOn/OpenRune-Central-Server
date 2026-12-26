UPDATE dodian.news SET status = 'draft', updated_at = now() WHERE id = ? RETURNING title
