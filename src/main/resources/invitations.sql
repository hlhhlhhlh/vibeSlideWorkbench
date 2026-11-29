CREATE TABLE deck_invites (
    deck_id INTEGER PRIMARY KEY REFERENCES decks(id),
    token_hash TEXT NOT NULL UNIQUE,
    permission TEXT NOT NULL CHECK (permission IN ('editor','viewer')),
    expires_at INTEGER NOT NULL
);
