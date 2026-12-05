ALTER TABLE slides ADD COLUMN edit_revision INTEGER NOT NULL DEFAULT 1 CHECK (edit_revision>0);
--
CREATE TRIGGER advance_slide_edit_revision
AFTER UPDATE OF title,page_type,required_text,content,local_style,selected_node_id,deleted_at ON slides
WHEN OLD.title IS NOT NEW.title OR OLD.page_type IS NOT NEW.page_type
    OR OLD.required_text IS NOT NEW.required_text OR OLD.content IS NOT NEW.content
    OR OLD.local_style IS NOT NEW.local_style OR OLD.selected_node_id IS NOT NEW.selected_node_id
    OR OLD.deleted_at IS NOT NEW.deleted_at
BEGIN
    UPDATE slides SET edit_revision=OLD.edit_revision+1 WHERE id=NEW.id;
END;
--
CREATE TABLE project_activity (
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
CREATE INDEX project_activity_by_deck ON project_activity(deck_id,id DESC);
--
CREATE INDEX project_activity_by_version ON project_activity(version_id) WHERE version_id IS NOT NULL;
