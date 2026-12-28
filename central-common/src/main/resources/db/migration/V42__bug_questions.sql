ALTER TABLE bug_reports ADD COLUMN asked TEXT NOT NULL DEFAULT '';

UPDATE bug_reports SET asked = 'part' WHERE question_asked;
