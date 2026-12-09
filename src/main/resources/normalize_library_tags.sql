CREATE TABLE library_item_tags (
    library_item_id INTEGER NOT NULL REFERENCES library_items(id) ON DELETE CASCADE,
    tag TEXT NOT NULL CHECK (length(trim(tag)) BETWEEN 1 AND 40),
    position INTEGER NOT NULL CHECK (position>0),
    PRIMARY KEY (library_item_id,tag),
    UNIQUE (library_item_id,position)
);
--
INSERT INTO library_item_tags(library_item_id,tag,position)
SELECT l.id,t.value,t.key+1 FROM library_items l,json_each(l.tags_json) t;
--
ALTER TABLE library_items DROP COLUMN tags_json;
--
CREATE INDEX library_items_by_tag ON library_item_tags(tag,library_item_id);
--
CREATE VIEW library_item_details AS
SELECT l.*,(SELECT json_group_array(t.tag ORDER BY t.position)
    FROM library_item_tags t WHERE t.library_item_id=l.id) AS tags_json
FROM library_items l;
