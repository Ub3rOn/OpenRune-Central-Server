UPDATE bug_reports SET question_asked = TRUE, asked = concat_ws(',', NULLIF(asked, ''), ?) WHERE id = ?
