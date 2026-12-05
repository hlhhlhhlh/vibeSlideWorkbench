INSERT INTO project_history_authors(id,name)
SELECT u.id,u.username FROM users u WHERE EXISTS (SELECT 1 FROM project_activity a WHERE a.actor_id=u.id)
ON CONFLICT(id) DO NOTHING;
--
CREATE TABLE project_activity_with_authors (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    deck_id INTEGER NOT NULL REFERENCES decks(id),
    actor_id INTEGER REFERENCES project_history_authors(id),
    action TEXT NOT NULL CHECK (action IN ('PAGE_ADDED','PAGE_DELETED','PAGE_RECOVERED','PAGE_RENAMED',
        'PAGE_MOVED','REQUIREMENTS_CHANGED','IMAGE_ADOPTED','IMAGE_UNADOPTED','VERSION_SAVED','PAGE_RESTORED')),
    slide_id INTEGER REFERENCES slides(id),
    page_number INTEGER CHECK (page_number>0),
    page_title TEXT,
    version_id INTEGER REFERENCES deck_versions(id) ON DELETE SET NULL,
    version_name TEXT,
    created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP
);
--
INSERT INTO project_activity_with_authors(id,deck_id,actor_id,action,slide_id,page_number,page_title,version_id,version_name,created_at)
SELECT id,deck_id,actor_id,action,slide_id,page_number,page_title,version_id,version_name,created_at FROM project_activity;
--
INSERT INTO sqlite_sequence(name,seq)
SELECT 'project_activity_with_authors', seq FROM sqlite_sequence WHERE name='project_activity'
AND NOT EXISTS (SELECT 1 FROM sqlite_sequence WHERE name='project_activity_with_authors');
--
UPDATE sqlite_sequence SET seq=MAX(seq, COALESCE((SELECT seq FROM sqlite_sequence WHERE name='project_activity'),0))
WHERE name='project_activity_with_authors';
--
DROP TABLE project_activity;
--
ALTER TABLE project_activity_with_authors RENAME TO project_activity;
--
CREATE INDEX project_activity_by_deck ON project_activity(deck_id,id DESC);
--
CREATE INDEX project_activity_by_version ON project_activity(version_id) WHERE version_id IS NOT NULL;
