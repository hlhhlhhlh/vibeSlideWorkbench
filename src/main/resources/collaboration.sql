CREATE TABLE cloud_accounts (
    id INTEGER PRIMARY KEY,
    email TEXT NOT NULL COLLATE NOCASE UNIQUE
);
--
ALTER TABLE decks ADD COLUMN owner_id INTEGER REFERENCES cloud_accounts(id);
--
CREATE INDEX decks_by_owner ON decks(owner_id);
--
CREATE TABLE deck_members (
    deck_id INTEGER NOT NULL REFERENCES decks(id),
    user_id INTEGER NOT NULL REFERENCES cloud_accounts(id),
    permission TEXT NOT NULL CHECK (permission IN ('editor','viewer')),
    PRIMARY KEY (deck_id,user_id)
);
--
CREATE INDEX memberships_by_user ON deck_members(user_id,deck_id);
