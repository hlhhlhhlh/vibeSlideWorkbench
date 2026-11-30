CREATE TABLE users (
    id INTEGER PRIMARY KEY,
    username TEXT NOT NULL COLLATE NOCASE UNIQUE,
    password_hash TEXT NOT NULL,
    workspace_admin INTEGER NOT NULL CHECK (workspace_admin IN (0,1)),
    created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP
);
--
ALTER TABLE decks ADD COLUMN owner_id INTEGER REFERENCES users(id);
--
CREATE INDEX decks_by_owner ON decks(owner_id);
--
CREATE TABLE deck_members (
    deck_id INTEGER NOT NULL REFERENCES decks(id),
    user_id INTEGER NOT NULL REFERENCES users(id),
    permission TEXT NOT NULL CHECK (permission IN ('editor','viewer')),
    PRIMARY KEY (deck_id,user_id)
);
--
CREATE INDEX memberships_by_user ON deck_members(user_id,deck_id);
