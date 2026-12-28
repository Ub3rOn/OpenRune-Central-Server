CREATE TABLE bug_reports (
    id SERIAL PRIMARY KEY,
    source TEXT NOT NULL,
    source_id TEXT NOT NULL,
    url TEXT NOT NULL,
    reporter_id TEXT NOT NULL,
    reporter_name TEXT NOT NULL,
    title TEXT NOT NULL,
    body TEXT NOT NULL,
    attachments INTEGER NOT NULL DEFAULT 0,
    issue_number INTEGER NULL UNIQUE,
    filed_at TIMESTAMPTZ NULL,
    triaged BOOLEAN NOT NULL DEFAULT FALSE,
    invalid_triages INTEGER NOT NULL DEFAULT 0,
    question_asked BOOLEAN NOT NULL DEFAULT FALSE,
    answer_triaged BOOLEAN NOT NULL DEFAULT FALSE,
    announced_state TEXT NOT NULL DEFAULT 'open',
    attempts INTEGER NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (source, source_id)
);

CREATE TABLE bug_messages (
    id SERIAL PRIMARY KEY,
    report_id INTEGER NOT NULL REFERENCES bug_reports(id) ON DELETE CASCADE,
    target TEXT NOT NULL CHECK (target IN ('reporter', 'issue')),
    source_message_id TEXT NULL,
    body TEXT NOT NULL,
    attachments INTEGER NOT NULL DEFAULT 0,
    attempts INTEGER NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    done_at TIMESTAMPTZ NULL,
    UNIQUE (report_id, source_message_id)
);
