ALTER TABLE decks ADD COLUMN purge_after TEXT;
--
ALTER TABLE decks ADD COLUMN purged_at TEXT;
--
ALTER TABLE slides ADD COLUMN purge_after TEXT;
--
ALTER TABLE slides ADD COLUMN purged_at TEXT;
--
ALTER TABLE image_nodes ADD COLUMN deleted_at TEXT;
--
ALTER TABLE image_nodes ADD COLUMN purge_after TEXT;
--
ALTER TABLE assets ADD COLUMN file_deleted_at TEXT;
--
ALTER TABLE exports ADD COLUMN file_deleted_at TEXT;
--
CREATE INDEX trash_deck_deadline ON decks(purge_after) WHERE purged_at IS NULL AND deleted_at IS NOT NULL;
--
CREATE INDEX trash_slide_deadline ON slides(purge_after) WHERE purged_at IS NULL AND deleted_at IS NOT NULL;
--
CREATE INDEX trash_node_deadline ON image_nodes(purge_after) WHERE cleared_at IS NULL AND deleted_at IS NOT NULL;
--
CREATE INDEX active_asset_nodes ON image_nodes(asset_id) WHERE cleared_at IS NULL;
--
CREATE INDEX export_items_by_node ON export_items(node_id);
