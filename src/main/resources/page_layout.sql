ALTER TABLE slides ADD COLUMN layout_json TEXT NOT NULL DEFAULT '[]' CHECK (json_type(layout_json)='array');
--
ALTER TABLE deck_version_slides ADD COLUMN layout_json TEXT NOT NULL DEFAULT '[]' CHECK (json_type(layout_json)='array');
--
DROP TRIGGER advance_slide_edit_revision;
--
CREATE TRIGGER advance_slide_edit_revision
AFTER UPDATE OF title,page_type,required_text,content,local_style,selected_node_id,deleted_at,layout_json ON slides
WHEN OLD.title IS NOT NEW.title OR OLD.page_type IS NOT NEW.page_type
    OR OLD.required_text IS NOT NEW.required_text OR OLD.content IS NOT NEW.content
    OR OLD.local_style IS NOT NEW.local_style OR OLD.selected_node_id IS NOT NEW.selected_node_id
    OR OLD.deleted_at IS NOT NEW.deleted_at OR OLD.layout_json IS NOT NEW.layout_json
BEGIN
    UPDATE slides SET edit_revision=OLD.edit_revision+1 WHERE id=NEW.id;
END;
