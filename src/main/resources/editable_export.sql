ALTER TABLE exports ADD COLUMN layout_snapshot_json TEXT CHECK (json_type(layout_snapshot_json)='array');
