-- Read-only projection for a co-located workbench and its own cloud service.
-- Each result is an instance count, not a count of conceptual types.
WITH
e1_user AS (
    SELECT w.id AS local_id, c.id AS cloud_id
    FROM workbench_identities w LEFT JOIN cloud_users c
        ON w.kind='cloud' AND LOWER(w.name)=c.email
    UNION ALL
    SELECT NULL, c.id FROM cloud_users c WHERE NOT EXISTS (
        SELECT 1 FROM workbench_identities w WHERE w.kind='cloud' AND LOWER(w.name)=c.email)
),
e2_project AS (SELECT id FROM decks),
e3_page AS (SELECT id,deck_id,selected_node_id FROM slide_details),
e4_candidate AS (SELECT id,slide_id,library_item_id FROM image_node_details),
e5_material AS (
    SELECT 'local' AS scope_name,id,name FROM library_items
    UNION ALL SELECT 'cloud',id,name FROM images
),
e6_snapshot AS (
    SELECT 'version' AS kind,id,deck_id,created_at FROM deck_versions
    UNION ALL SELECT 'export',id,deck_id,created_at FROM exports
),
r1_participate AS (
    SELECT owner_id AS user_id,id AS deck_id,'owner' AS role_name FROM decks WHERE owner_id IS NOT NULL
    UNION ALL SELECT user_id,deck_id,permission FROM deck_members
),
r2_contain AS (SELECT deck_id,id AS slide_id FROM e3_page),
r3_collect AS (
    SELECT p.id AS slide_id,n.id AS node_id,(p.selected_node_id <=> n.id) AS adopted
    FROM e3_page p JOIN e4_candidate n ON n.slide_id=p.id
),
r4_reuse AS (
    SELECT 'local' AS scope_name,library_item_id AS material_id,id AS node_id
    FROM e4_candidate WHERE library_item_id IS NOT NULL
),
r5_submit AS (SELECT user_id,'cloud' AS scope_name,id AS material_id FROM images),
r6_preserve AS (SELECT deck_id,kind,id AS snapshot_id FROM e6_snapshot),
r7_capture AS (
    SELECT 'version' AS kind,version_id AS snapshot_id,source_slide_id AS slide_id,position
    FROM deck_version_slides
),
r8_output AS (
    SELECT 'export' AS kind,export_id AS snapshot_id,node_id,position FROM export_items
),
r9_author AS (
    SELECT created_by AS user_id,'version' AS kind,id AS snapshot_id
    FROM deck_versions WHERE created_by IS NOT NULL
)
SELECT 'E1' AS code, COUNT(*) AS instances FROM e1_user
UNION ALL SELECT 'E2',COUNT(*) FROM e2_project
UNION ALL SELECT 'E3',COUNT(*) FROM e3_page
UNION ALL SELECT 'E4',COUNT(*) FROM e4_candidate
UNION ALL SELECT 'E5',COUNT(*) FROM e5_material
UNION ALL SELECT 'E6',COUNT(*) FROM e6_snapshot
UNION ALL SELECT 'R1',COUNT(*) FROM r1_participate
UNION ALL SELECT 'R2',COUNT(*) FROM r2_contain
UNION ALL SELECT 'R3',COUNT(*) FROM r3_collect
UNION ALL SELECT 'R4',COUNT(*) FROM r4_reuse
UNION ALL SELECT 'R5',COUNT(*) FROM r5_submit
UNION ALL SELECT 'R6',COUNT(*) FROM r6_preserve
UNION ALL SELECT 'R7',COUNT(*) FROM r7_capture
UNION ALL SELECT 'R8',COUNT(*) FROM r8_output
UNION ALL SELECT 'R9',COUNT(*) FROM r9_author;
