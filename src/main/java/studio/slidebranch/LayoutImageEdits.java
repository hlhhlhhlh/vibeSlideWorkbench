package studio.slidebranch;

import com.google.gson.JsonArray;
import com.google.gson.JsonParser;
import java.sql.SQLException;
import java.util.Map;
import static studio.slidebranch.Database.number;

final class LayoutImageEdits {
    private final Database db;

    LayoutImageEdits(Database db) {
        this.db = db;
    }

    boolean canEdit(long slide, long revision, long source) throws SQLException {
        return match(slide, revision, source, 0) != null;
    }

    Long sourceAsset(long slide, long revision, long candidate) throws SQLException {
        var match = match(slide, revision, candidate, 0);
        if (match != null) return number(match, "source_asset");
        var related = db.rows("""
                WITH RECURSIVE page AS (
                    SELECT id, layout_json FROM slides WHERE id=? AND edit_revision=? AND deleted_at IS NULL
                ), lineage(origin, asset_id, ancestor, distance) AS (
                    SELECT n.id, n.asset_id, n.id, 0
                    FROM page JOIN image_nodes n ON n.slide_id=page.id
                    WHERE n.deleted_at IS NULL AND n.cleared_at IS NULL AND (
                        n.id=? OR EXISTS (
                            SELECT 1 FROM json_each(page.layout_json) layer
                            WHERE layer.value->>'type'='image' AND layer.value->>'assetId'=n.asset_id
                        )
                    )
                    UNION ALL
                    SELECT l.origin, l.asset_id, p.id, l.distance+1
                    FROM lineage l JOIN image_nodes n ON n.id=l.ancestor
                    JOIN generation_jobs j ON j.id=n.job_id
                    JOIN image_nodes p ON p.id=j.source_node_id AND p.slide_id=n.slide_id AND p.id<n.id
                )
                SELECT placed.asset_id, MIN(placed.distance+candidate.distance) AS distance
                FROM lineage placed JOIN lineage candidate ON candidate.ancestor=placed.ancestor
                WHERE candidate.origin=? AND placed.origin<>candidate.origin
                GROUP BY placed.asset_id
                ORDER BY distance LIMIT 2
                """, slide, revision, candidate, candidate);
        if (related.isEmpty()) return null;
        var nearest = related.getFirst();
        if (related.size() == 2 && number(nearest, "distance") == number(related.get(1), "distance")) return null;
        return number(nearest, "asset_id");
    }

    static JsonArray replace(JsonArray current, long source, long asset) {
        var layers = current.deepCopy();
        for (var value : layers) {
            var layer = value.getAsJsonObject();
            if ("image".equals(layer.get("type").getAsString()) && layer.get("assetId").getAsLong() == source) {
                layer.addProperty("assetId", asset);
            }
        }
        return layers;
    }

    boolean apply(long slide, long revision, long candidate) throws Exception {
        return db.transaction(() -> {
            var replacement = match(slide, revision, candidate, 1);
            if (replacement == null) return false;
            long source = number(replacement, "source_asset");
            long asset = number(replacement, "result_asset");
            if (source == asset) return true;
            var current = JsonParser.parseString((String) replacement.get("layout_json")).getAsJsonArray();
            return db.execute("""
                    UPDATE slides SET layout_json=?, selected_node_id=CASE
                        WHEN (SELECT asset_id FROM image_nodes WHERE id=selected_node_id)=? THEN ?
                        ELSE selected_node_id END
                    WHERE id=? AND edit_revision=?
                    """, replace(current, source, asset).toString(), source, candidate, slide, revision) == 1;
        });
    }

    private Map<String, Object> match(long slide, long revision, long candidate, int minDepth) throws SQLException {
        var rows = db.rows("""
                WITH RECURSIVE scope AS (
                    SELECT s.id AS slide_id, s.layout_json, n.id AS node_id, n.asset_id AS result_asset
                    FROM slides s JOIN decks d ON d.id=s.deck_id
                    JOIN image_nodes n ON n.slide_id=s.id AND n.id=?
                    JOIN assets a ON a.id=n.asset_id AND a.purged_at IS NULL
                    WHERE s.id=? AND s.edit_revision=? AND s.deleted_at IS NULL AND d.deleted_at IS NULL
                        AND n.deleted_at IS NULL AND n.cleared_at IS NULL
                ), chain(id, asset_id, depth) AS (
                    SELECT node_id, result_asset, 0 FROM scope
                    UNION ALL
                    SELECT p.id, p.asset_id, chain.depth+1
                    FROM chain JOIN image_nodes n ON n.id=chain.id
                    JOIN generation_jobs j ON j.id=n.job_id
                    JOIN image_nodes p ON p.id=j.source_node_id AND p.slide_id=n.slide_id AND p.id<n.id
                )
                SELECT chain.asset_id AS source_asset, scope.result_asset, scope.layout_json
                FROM chain, scope
                WHERE chain.depth>=? AND EXISTS (
                    SELECT 1 FROM json_each(scope.layout_json) layer
                    WHERE layer.value->>'type'='image' AND layer.value->>'assetId'=chain.asset_id
                )
                ORDER BY chain.depth LIMIT 1
                """, candidate, slide, revision, minDepth);
        return rows.isEmpty() ? null : rows.getFirst();
    }
}
