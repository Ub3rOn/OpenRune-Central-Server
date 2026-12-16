SELECT id, at, actor_account_id, actor_name, action, target_account_id, details::text AS details
FROM admin_audit_log
ORDER BY id DESC
LIMIT ? OFFSET ?
