ALTER TABLE decks ADD COLUMN master_layout_json TEXT NOT NULL DEFAULT '[]' CHECK (json_type(master_layout_json)='array');
--
ALTER TABLE decks ADD COLUMN master_revision INTEGER NOT NULL DEFAULT 1 CHECK (master_revision>0);
--
ALTER TABLE slides ADD COLUMN use_master INTEGER NOT NULL DEFAULT 0 CHECK (use_master IN (0,1));
--
ALTER TABLE deck_versions ADD COLUMN master_layout_json TEXT NOT NULL DEFAULT '[]' CHECK (json_type(master_layout_json)='array');
--
ALTER TABLE deck_version_slides ADD COLUMN use_master INTEGER NOT NULL DEFAULT 0 CHECK (use_master IN (0,1));
--
DROP TRIGGER advance_slide_edit_revision;
--
CREATE TRIGGER advance_slide_edit_revision
AFTER UPDATE OF title,page_type,required_text,content,local_style,selected_node_id,deleted_at,layout_json,use_master ON slides
WHEN OLD.title IS NOT NEW.title OR OLD.page_type IS NOT NEW.page_type
    OR OLD.required_text IS NOT NEW.required_text OR OLD.content IS NOT NEW.content
    OR OLD.local_style IS NOT NEW.local_style OR OLD.selected_node_id IS NOT NEW.selected_node_id
    OR OLD.deleted_at IS NOT NEW.deleted_at OR OLD.layout_json IS NOT NEW.layout_json
    OR OLD.use_master IS NOT NEW.use_master
BEGIN
    UPDATE slides SET edit_revision=OLD.edit_revision+1 WHERE id=NEW.id;
END;
