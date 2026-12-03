ALTER TABLE slides ADD COLUMN layout_options_json TEXT NOT NULL DEFAULT '[]'
    CHECK (json_type(layout_options_json)='array');
--
CREATE VIEW slide_layout_option_assets AS
SELECT s.id AS slide_id, s.deck_id, layer.value->>'assetId' AS asset_id
FROM slides s, json_each(s.layout_options_json) option, json_each(option.value, '$.layers') layer
WHERE s.purged_at IS NULL AND layer.value->>'type'='image';
