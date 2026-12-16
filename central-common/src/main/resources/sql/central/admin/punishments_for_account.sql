SELECT p.id, p.scope, p.character_id, p.kind, p.issued_at, p.expires_at, p.reason, p.issued_by, p.status
FROM punishments p
WHERE (p.scope = 'account' AND p.account_id = ?)
   OR (p.scope = 'character'
       AND p.character_id IN (SELECT c.id FROM account_characters c WHERE c.account_id = ?))
ORDER BY p.issued_at DESC, p.id DESC
