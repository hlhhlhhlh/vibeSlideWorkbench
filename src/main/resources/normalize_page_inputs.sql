CREATE TABLE slide_requirements (
    id INTEGER PRIMARY KEY,
    slide_id INTEGER NOT NULL REFERENCES slides(id),
    revision INTEGER NOT NULL CHECK (revision>0),
    page_type TEXT NOT NULL,
    required_text TEXT NOT NULL,
    content TEXT NOT NULL,
    local_style TEXT NOT NULL,
    UNIQUE (slide_id,revision)
);
--
INSERT INTO slide_requirements(slide_id,revision,page_type,required_text,content,local_style)
    SELECT id,requirements_revision,page_type,required_text,content,local_style FROM slides
    UNION
    SELECT slide_id,requirements_snapshot_json->>'revision',requirements_snapshot_json->>'page_type',
        requirements_snapshot_json->>'required_text',requirements_snapshot_json->>'content',
        requirements_snapshot_json->>'local_style' FROM generation_jobs
    UNION
    SELECT slide_id,requirements_snapshot_json->>'revision',requirements_snapshot_json->>'page_type',
        requirements_snapshot_json->>'required_text',requirements_snapshot_json->>'content',
        requirements_snapshot_json->>'local_style' FROM image_nodes WHERE requirements_snapshot_json IS NOT NULL;
--
CREATE TABLE slides_new (
    id INTEGER PRIMARY KEY,
    deck_id INTEGER NOT NULL REFERENCES decks(id),
    position INTEGER NOT NULL CHECK (position>0),
    title TEXT NOT NULL,
    selected_node_id INTEGER REFERENCES image_nodes(id),
    deleted_at TEXT,
    requirements_revision INTEGER NOT NULL DEFAULT 1 CHECK (requirements_revision>0),
    purge_after TEXT,
    purged_at TEXT,
    edit_revision INTEGER NOT NULL DEFAULT 1 CHECK (edit_revision>0),
    FOREIGN KEY (id,requirements_revision) REFERENCES slide_requirements(slide_id,revision)
        DEFERRABLE INITIALLY DEFERRED
);
--
INSERT INTO slides_new
SELECT id,deck_id,position,title,selected_node_id,deleted_at,requirements_revision,purge_after,purged_at,edit_revision
FROM slides;
--
CREATE TABLE generation_jobs_new (
    id INTEGER PRIMARY KEY,
    requirements_id INTEGER REFERENCES slide_requirements(id),
    source_node_id INTEGER REFERENCES image_nodes(id),
    retry_of_job_id INTEGER REFERENCES generation_jobs(id),
    project_style_at_submission TEXT,
    instruction TEXT,
    provider TEXT NOT NULL,
    model TEXT NOT NULL,
    image_size TEXT,
    provider_task_id TEXT,
    unit_price_cents INTEGER CHECK (unit_price_cents>=0),
    status TEXT NOT NULL CHECK (status IN ('queued','running','succeeded','failed')),
    error_message TEXT,
    created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP,
    started_at TEXT,
    finished_at TEXT,
    CHECK (retry_of_job_id IS NULL OR retry_of_job_id<id),
    CHECK (CASE WHEN retry_of_job_id IS NULL THEN requirements_id IS NOT NULL AND instruction IS NOT NULL
           ELSE requirements_id IS NULL AND source_node_id IS NULL
             AND project_style_at_submission IS NULL AND instruction IS NULL END)
);
--
INSERT INTO generation_jobs_new(id,requirements_id,source_node_id,retry_of_job_id,project_style_at_submission,
    instruction,provider,model,image_size,provider_task_id,unit_price_cents,status,error_message,
    created_at,started_at,finished_at)
SELECT j.id,CASE WHEN j.retry_of_job_id IS NULL THEN r.id END,
    CASE WHEN j.retry_of_job_id IS NULL THEN j.source_node_id END,j.retry_of_job_id,
    CASE WHEN j.retry_of_job_id IS NULL THEN j.requirements_snapshot_json->>'style' END,
    CASE WHEN j.retry_of_job_id IS NULL THEN j.instruction END,
    j.provider,j.model,j.image_size,j.provider_task_id,j.unit_price_cents,j.status,j.error_message,
    j.created_at,j.started_at,j.finished_at
FROM generation_jobs j JOIN slide_requirements r
    ON r.slide_id=j.slide_id AND r.revision=j.requirements_snapshot_json->>'revision';
--
CREATE TABLE image_nodes_new (
    id INTEGER PRIMARY KEY,
    own_asset_id INTEGER REFERENCES assets(id),
    job_id INTEGER UNIQUE REFERENCES generation_jobs(id),
    library_item_id INTEGER REFERENCES library_items(id),
    requirements_id INTEGER REFERENCES slide_requirements(id),
    project_style_at_upload TEXT,
    created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP,
    cleared_at TEXT,
    deleted_at TEXT,
    purge_after TEXT,
    CHECK ((own_asset_id IS NULL)<>(library_item_id IS NULL)),
    CHECK ((job_id IS NULL)<>(requirements_id IS NULL)),
    CHECK (job_id IS NULL OR (library_item_id IS NULL AND project_style_at_upload IS NULL))
);
--
INSERT INTO image_nodes_new
SELECT n.id,CASE WHEN n.library_item_id IS NULL THEN n.asset_id END,n.job_id,n.library_item_id,r.id,
    n.requirements_snapshot_json->>'style',n.created_at,n.cleared_at,n.deleted_at,n.purge_after
FROM image_nodes n LEFT JOIN slide_requirements r
    ON r.slide_id=n.slide_id AND r.revision=n.requirements_snapshot_json->>'revision';
--
DROP TRIGGER advance_slide_edit_revision;
--
DROP TRIGGER node_job_input;
--
DROP TRIGGER node_library_asset;
--
DROP TRIGGER immutable_image_node;
--
DROP TRIGGER immutable_job_input;
--
DROP TRIGGER successful_job_result;
--
DROP TRIGGER export_node_deck;
--
DROP TABLE generation_jobs;
--
DROP TABLE image_nodes;
--
DROP TABLE slides;
--
ALTER TABLE slides_new RENAME TO slides;
--
ALTER TABLE generation_jobs_new RENAME TO generation_jobs;
--
ALTER TABLE image_nodes_new RENAME TO image_nodes;
--
CREATE UNIQUE INDEX active_slide_position ON slides(deck_id,position) WHERE deleted_at IS NULL;
--
CREATE INDEX trash_slide_deadline ON slides(purge_after) WHERE purged_at IS NULL AND deleted_at IS NOT NULL;
--
CREATE INDEX jobs_by_requirements ON generation_jobs(requirements_id,id) WHERE requirements_id IS NOT NULL;
--
CREATE INDEX jobs_by_retry ON generation_jobs(retry_of_job_id) WHERE retry_of_job_id IS NOT NULL;
--
CREATE INDEX nodes_by_requirements ON image_nodes(requirements_id,id) WHERE requirements_id IS NOT NULL;
--
CREATE INDEX nodes_by_library_item ON image_nodes(library_item_id) WHERE library_item_id IS NOT NULL;
--
CREATE INDEX trash_node_deadline ON image_nodes(purge_after) WHERE cleared_at IS NULL AND deleted_at IS NOT NULL;
--
CREATE INDEX active_asset_nodes ON image_nodes(own_asset_id) WHERE cleared_at IS NULL AND own_asset_id IS NOT NULL;
--
CREATE VIEW slide_details AS
SELECT s.*, r.page_type, r.required_text, r.content, r.local_style, r.id AS requirements_id
FROM slides s JOIN slide_requirements r ON r.slide_id=s.id AND r.revision=s.requirements_revision;
--
CREATE VIEW generation_job_details AS
WITH RECURSIVE inputs(id,requirements_id,source_node_id,instruction,project_style) AS (
    SELECT id,requirements_id,source_node_id,instruction,project_style_at_submission FROM generation_jobs
    WHERE retry_of_job_id IS NULL
    UNION ALL
    SELECT j.id,i.requirements_id,i.source_node_id,i.instruction,i.project_style
    FROM generation_jobs j JOIN inputs i ON i.id=j.retry_of_job_id
)
SELECT j.id,r.slide_id,i.source_node_id,j.retry_of_job_id,i.instruction,j.provider,j.model,j.image_size,
    j.provider_task_id,j.unit_price_cents,'USD' AS currency,
    CASE WHEN j.unit_price_cents=0 OR j.status='succeeded' THEN j.unit_price_cents END AS estimated_cost_cents,
    CASE WHEN j.unit_price_cents IS NULL THEN 'unknown'
         WHEN j.unit_price_cents=0 OR j.status='succeeded' THEN 'estimated' ELSE 'pending' END AS billing_status,
    j.status,j.error_message,j.created_at,j.started_at,j.finished_at,r.revision AS board_id,
    json_object('revision',r.revision,'page_type',r.page_type,'required_text',r.required_text,
        'content',r.content,'local_style',r.local_style,'style',i.project_style) AS requirements_snapshot_json
FROM generation_jobs j JOIN inputs i ON i.id=j.id JOIN slide_requirements r ON r.id=i.requirements_id;
--
CREATE VIEW image_node_details AS
SELECT n.id,COALESCE(r.slide_id,j.slide_id) AS slide_id,COALESCE(n.own_asset_id,l.asset_id) AS asset_id,
    n.job_id,n.library_item_id,n.created_at,n.cleared_at,n.deleted_at,n.purge_after,
    CASE WHEN r.id IS NOT NULL THEN json_object('revision',r.revision,'page_type',r.page_type,
        'required_text',r.required_text,'content',r.content,'local_style',r.local_style,
        'style',n.project_style_at_upload) END AS requirements_snapshot_json
FROM image_nodes n LEFT JOIN slide_requirements r ON r.id=n.requirements_id
LEFT JOIN generation_job_details j ON j.id=n.job_id LEFT JOIN library_items l ON l.id=n.library_item_id;
--
CREATE VIEW project_activity_details AS
SELECT a.id,COALESCE(s.deck_id,v.deck_id,a.archived_deck_id) AS deck_id,a.actor_id,a.action,
    a.slide_id,a.page_number,a.page_title,a.version_id,COALESCE(v.name,a.archived_version_name) AS version_name,
    a.created_at
FROM project_activity a LEFT JOIN slides s ON s.id=a.slide_id LEFT JOIN deck_versions v ON v.id=a.version_id;
--
CREATE TRIGGER advance_slide_edit_revision
AFTER UPDATE OF title,requirements_revision,selected_node_id,deleted_at ON slides
WHEN OLD.title IS NOT NEW.title OR OLD.requirements_revision IS NOT NEW.requirements_revision
    OR OLD.selected_node_id IS NOT NEW.selected_node_id OR OLD.deleted_at IS NOT NEW.deleted_at
BEGIN
    UPDATE slides SET edit_revision=OLD.edit_revision+1 WHERE id=NEW.id;
END;
--
CREATE TRIGGER select_image_from_slide BEFORE UPDATE OF selected_node_id ON slides
WHEN NEW.selected_node_id IS NOT NULL AND NOT EXISTS (
    SELECT 1 FROM image_node_details WHERE id=NEW.selected_node_id AND slide_id=NEW.id)
BEGIN
    SELECT RAISE(ABORT,'Selected image must belong to the same slide');
END;
--
CREATE TRIGGER insert_selected_image_from_slide BEFORE INSERT ON slides
WHEN NEW.selected_node_id IS NOT NULL
BEGIN
    SELECT RAISE(ABORT,'A new slide cannot start with a selected image');
END;
--
CREATE TRIGGER immutable_slide_requirements BEFORE UPDATE ON slide_requirements
BEGIN
    SELECT RAISE(ABORT,'Page requirements history is immutable');
END;
--
CREATE TRIGGER job_source_page BEFORE INSERT ON generation_jobs
WHEN NEW.source_node_id IS NOT NULL AND NOT EXISTS (
    SELECT 1 FROM slide_requirements r JOIN image_node_details n ON n.slide_id=r.slide_id
    WHERE r.id=NEW.requirements_id AND n.id=NEW.source_node_id)
BEGIN
    SELECT RAISE(ABORT,'Source image must belong to the same slide');
END;
--
CREATE TRIGGER node_job_input BEFORE INSERT ON image_nodes
WHEN NEW.job_id IS NOT NULL AND NOT EXISTS (
    SELECT 1 FROM generation_jobs WHERE id=NEW.job_id AND status='running')
BEGIN
    SELECT RAISE(ABORT,'Result image requires a running job');
END;
--
CREATE TRIGGER node_library_asset BEFORE INSERT ON image_nodes
WHEN NEW.library_item_id IS NOT NULL AND NOT EXISTS (
    SELECT 1 FROM library_items WHERE id=NEW.library_item_id AND deleted_at IS NULL)
BEGIN
    SELECT RAISE(ABORT,'Library image must use an available material');
END;
--
CREATE TRIGGER immutable_image_node BEFORE UPDATE OF
    id,own_asset_id,job_id,library_item_id,requirements_id,project_style_at_upload,created_at ON image_nodes
BEGIN
    SELECT RAISE(ABORT,'Image node history is immutable');
END;
--
CREATE TRIGGER immutable_job_input BEFORE UPDATE OF
    id,requirements_id,source_node_id,retry_of_job_id,project_style_at_submission,instruction,
    provider,model,image_size,unit_price_cents ON generation_jobs
BEGIN
    SELECT RAISE(ABORT,'Job inputs are immutable');
END;
--
CREATE TRIGGER successful_job_result BEFORE UPDATE OF status ON generation_jobs
WHEN NEW.status='succeeded' AND NOT EXISTS (SELECT 1 FROM image_nodes WHERE job_id=NEW.id)
BEGIN
    SELECT RAISE(ABORT,'Successful jobs require a result image');
END;
--
CREATE TRIGGER export_node_deck BEFORE INSERT ON export_items
WHEN NOT EXISTS (
    SELECT 1 FROM image_node_details n JOIN slides s ON s.id=n.slide_id JOIN exports e ON e.deck_id=s.deck_id
    WHERE n.id=NEW.node_id AND e.id=NEW.export_id)
BEGIN
    SELECT RAISE(ABORT,'Export node does not belong to deck');
END;
