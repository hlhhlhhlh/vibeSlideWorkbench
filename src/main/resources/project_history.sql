CREATE TABLE deck_versions (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    deck_id INTEGER NOT NULL REFERENCES decks(id),
    name TEXT NOT NULL CHECK (length(trim(name)) BETWEEN 1 AND 100),
    deck_title TEXT NOT NULL,
    deck_style TEXT NOT NULL,
    created_by INTEGER REFERENCES project_history_authors(id),
    created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP
);
--
CREATE INDEX deck_versions_by_deck ON deck_versions(deck_id,id DESC);
--
CREATE TABLE deck_version_slides (
    version_id INTEGER NOT NULL REFERENCES deck_versions(id) ON DELETE CASCADE,
    source_slide_id INTEGER NOT NULL REFERENCES slides(id),
    position INTEGER NOT NULL CHECK (position>0),
    title TEXT NOT NULL,
    page_type TEXT NOT NULL,
    required_text TEXT NOT NULL,
    content TEXT NOT NULL,
    local_style TEXT NOT NULL,
    asset_id INTEGER REFERENCES assets(id),
    PRIMARY KEY(version_id,source_slide_id),
    UNIQUE(version_id,position)
);
--
CREATE INDEX deck_version_assets ON deck_version_slides(asset_id) WHERE asset_id IS NOT NULL;
