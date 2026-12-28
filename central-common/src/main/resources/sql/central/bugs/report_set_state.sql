UPDATE bug_reports SET announced_state = ? WHERE issue_number = ? AND announced_state <> ? RETURNING id
