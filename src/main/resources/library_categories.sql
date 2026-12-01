CREATE TABLE library_categories (
    id INTEGER PRIMARY KEY,
    name TEXT NOT NULL COLLATE NOCASE UNIQUE CHECK (length(trim(name)) BETWEEN 1 AND 60)
);
--
ALTER TABLE library_items ADD COLUMN category_id INTEGER REFERENCES library_categories(id);
--
CREATE INDEX library_items_by_category ON library_items(category_id,id DESC) WHERE deleted_at IS NULL;
