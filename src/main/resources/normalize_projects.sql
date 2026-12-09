CREATE TABLE workbench_identities (
    id INTEGER PRIMARY KEY,
    name TEXT NOT NULL,
    kind TEXT NOT NULL CHECK (kind IN ('cloud','archived'))
);
--
CREATE UNIQUE INDEX workbench_cloud_email ON workbench_identities(name COLLATE NOCASE) WHERE kind='cloud';
--
INSERT INTO workbench_identities(id,name,kind) SELECT id,email,'cloud' FROM cloud_accounts;
--
CREATE TEMP TABLE author_migration AS
SELECT a.id AS old_id, a.name,
    CASE WHEN a.name=c.email COLLATE BINARY THEN c.id END AS cloud_id,
    a.id+(SELECT COALESCE(MAX(id),0) FROM cloud_accounts) AS archive_id
FROM project_history_authors a LEFT JOIN cloud_accounts c ON c.id=a.account_id;
--
INSERT INTO workbench_identities(id,name,kind)
SELECT archive_id,name,'archived' FROM author_migration WHERE cloud_id IS NULL;
--
CREATE TABLE decks_new (
    id INTEGER PRIMARY KEY,
    title TEXT NOT NULL,
    created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP,
    style TEXT NOT NULL DEFAULT '',
    deleted_at TEXT,
    purge_after TEXT,
    purged_at TEXT,
    owner_id INTEGER REFERENCES workbench_identities(id),
    invite_token_hash TEXT NOT NULL UNIQUE DEFAULT (lower(hex(randomblob(32)))),
    invite_permission TEXT NOT NULL DEFAULT 'viewer' CHECK (invite_permission IN ('editor','viewer')),
    invite_expires_at INTEGER NOT NULL DEFAULT 0
);
--
INSERT INTO decks_new
SELECT d.id,d.title,d.created_at,d.style,d.deleted_at,d.purge_after,d.purged_at,d.owner_id,
    COALESCE(i.token_hash,lower(hex(randomblob(32)))),COALESCE(i.permission,'viewer'),COALESCE(i.expires_at,0)
FROM decks d LEFT JOIN deck_invites i ON i.deck_id=d.id;
--
CREATE TABLE deck_members_new (
    deck_id INTEGER NOT NULL REFERENCES decks(id),
    user_id INTEGER NOT NULL REFERENCES workbench_identities(id),
    permission TEXT NOT NULL CHECK (permission IN ('editor','viewer')),
    PRIMARY KEY (deck_id,user_id)
);
--
INSERT INTO deck_members_new SELECT deck_id,user_id,permission FROM deck_members;
--
CREATE TEMP TABLE project_sequences AS
SELECT name,seq FROM sqlite_sequence WHERE name IN ('deck_versions','project_activity');
--
CREATE TABLE deck_versions_new (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    deck_id INTEGER NOT NULL REFERENCES decks(id),
    name TEXT NOT NULL CHECK (length(trim(name)) BETWEEN 1 AND 100),
    deck_title TEXT NOT NULL,
    deck_style TEXT NOT NULL,
    created_by INTEGER REFERENCES workbench_identities(id),
    created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP
);
--
INSERT INTO deck_versions_new(id,deck_id,name,deck_title,deck_style,created_by,created_at)
SELECT v.id,v.deck_id,v.name,v.deck_title,v.deck_style,COALESCE(m.cloud_id,m.archive_id),v.created_at
FROM deck_versions v LEFT JOIN author_migration m ON m.old_id=v.created_by;
--
CREATE TABLE project_activity_new (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    actor_id INTEGER REFERENCES workbench_identities(id),
    action TEXT NOT NULL CHECK (action IN ('PAGE_ADDED','PAGE_DELETED','PAGE_RECOVERED','PAGE_RENAMED',
        'PAGE_MOVED','REQUIREMENTS_CHANGED','IMAGE_ADOPTED','IMAGE_UNADOPTED','VERSION_SAVED','PAGE_RESTORED')),
    slide_id INTEGER REFERENCES slides(id),
    page_number INTEGER CHECK (page_number>0),
    page_title TEXT,
    version_id INTEGER REFERENCES deck_versions(id),
    archived_deck_id INTEGER REFERENCES decks(id),
    archived_version_name TEXT,
    created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CHECK ((action='VERSION_SAVED' AND slide_id IS NULL
                AND (version_id IS NULL)<>(archived_deck_id IS NULL))
        OR (action<>'VERSION_SAVED' AND slide_id IS NOT NULL AND archived_deck_id IS NULL)),
    CHECK (version_id IS NULL OR archived_version_name IS NULL),
    CHECK (slide_id IS NOT NULL OR (page_number IS NULL AND page_title IS NULL))
);
--
INSERT INTO project_activity_new(id,actor_id,action,slide_id,page_number,page_title,version_id,
    archived_deck_id,archived_version_name,created_at)
SELECT a.id,COALESCE(m.cloud_id,m.archive_id),a.action,a.slide_id,a.page_number,a.page_title,a.version_id,
    CASE WHEN a.slide_id IS NULL AND a.version_id IS NULL THEN a.deck_id END,
    CASE WHEN a.version_id IS NULL THEN a.version_name END,a.created_at
FROM project_activity a LEFT JOIN author_migration m ON m.old_id=a.actor_id;
--
DROP TABLE project_activity;
--
DROP TABLE deck_versions;
--
DROP TABLE deck_members;
--
DROP TABLE deck_invites;
--
DROP TABLE decks;
--
DROP TABLE project_history_authors;
--
DROP TABLE cloud_accounts;
--
DROP TABLE author_migration;
--
ALTER TABLE decks_new RENAME TO decks;
--
ALTER TABLE deck_members_new RENAME TO deck_members;
--
ALTER TABLE deck_versions_new RENAME TO deck_versions;
--
ALTER TABLE project_activity_new RENAME TO project_activity;
--
DELETE FROM sqlite_sequence WHERE name IN ('deck_versions','project_activity')
    AND name IN (SELECT name FROM project_sequences);
--
INSERT INTO sqlite_sequence(name,seq) SELECT name,seq FROM project_sequences;
--
DROP TABLE project_sequences;
--
CREATE INDEX decks_by_owner ON decks(owner_id);
--
CREATE INDEX trash_deck_deadline ON decks(purge_after) WHERE purged_at IS NULL AND deleted_at IS NOT NULL;
--
CREATE INDEX memberships_by_user ON deck_members(user_id,deck_id);
--
CREATE INDEX deck_versions_by_deck ON deck_versions(deck_id,id DESC);
--
CREATE INDEX project_activity_by_slide ON project_activity(slide_id,id DESC) WHERE slide_id IS NOT NULL;
--
CREATE INDEX project_activity_by_version ON project_activity(version_id) WHERE version_id IS NOT NULL;
--
CREATE INDEX project_activity_by_archived_deck ON project_activity(archived_deck_id)
    WHERE archived_deck_id IS NOT NULL;
--
CREATE TRIGGER archive_deleted_version_activity BEFORE DELETE ON deck_versions
BEGIN
    UPDATE project_activity
    SET archived_version_name=OLD.name,
        archived_deck_id=CASE WHEN slide_id IS NULL THEN OLD.deck_id END,
        version_id=NULL
    WHERE version_id=OLD.id;
END;
