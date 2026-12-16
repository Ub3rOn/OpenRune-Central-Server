SELECT id, world_id, reboot_at, message, created_by, created_at
FROM world_reboot_schedules
WHERE status = 'active' AND reboot_at > NOW()
ORDER BY reboot_at ASC
