INSERT INTO project_history_authors(id,name)
SELECT u.id,u.username FROM users u WHERE EXISTS (SELECT 1 FROM deck_versions v WHERE v.created_by=u.id);
--
CREATE TABLE deck_versions_with_authors (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    deck_id INTEGER NOT NULL REFERENCES decks(id),
    name TEXT NOT NULL CHECK (length(trim(name)) BETWEEN 1 AND 100),
    deck_title TEXT NOT NULL,
    deck_style TEXT NOT NULL,
    created_by INTEGER REFERENCES project_history_authors(id),
    created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP
);
--
INSERT INTO deck_versions_with_authors(id,deck_id,name,deck_title,deck_style,created_by,created_at)
SELECT id,deck_id,name,deck_title,deck_style,created_by,created_at FROM deck_versions;
--
INSERT INTO sqlite_sequence(name,seq)
SELECT 'deck_versions_with_authors', seq FROM sqlite_sequence WHERE name='deck_versions'
AND NOT EXISTS (SELECT 1 FROM sqlite_sequence WHERE name='deck_versions_with_authors');
--
UPDATE sqlite_sequence SET seq=MAX(seq, COALESCE((SELECT seq FROM sqlite_sequence WHERE name='deck_versions'),0))
WHERE name='deck_versions_with_authors';
--
DROP TABLE deck_versions;
--
ALTER TABLE deck_versions_with_authors RENAME TO deck_versions;
--
CREATE INDEX deck_versions_by_deck ON deck_versions(deck_id,id DESC);
