INSERT INTO admin_audit_log (actor_account_id, actor_name, action, target_account_id, details)
VALUES (?, ?, ?, ?, ?::jsonb)
