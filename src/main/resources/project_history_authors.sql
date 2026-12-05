CREATE TABLE project_history_authors (
    id INTEGER PRIMARY KEY,
    name TEXT NOT NULL,
    account_id INTEGER UNIQUE REFERENCES cloud_accounts(id)
);
