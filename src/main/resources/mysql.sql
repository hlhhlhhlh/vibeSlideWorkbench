CREATE TABLE assets (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    sha256 VARCHAR(320) NOT NULL UNIQUE,
    storage_key VARCHAR(320) NOT NULL UNIQUE,
    mime_type LONGTEXT NOT NULL,
    width BIGINT NOT NULL,
    height BIGINT NOT NULL,
    byte_size BIGINT NOT NULL,
    purged_at DATETIME,
    file_deleted_at DATETIME
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE snapshots (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    deck_id BIGINT NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    name VARCHAR(320),
    deck_title LONGTEXT,
    deck_style LONGTEXT,
    created_by BIGINT,
    format ENUM('pptx','pdf'),
    status ENUM('queued','running','succeeded','failed'),
    error_message LONGTEXT,
    finished_at DATETIME,
    file_deleted_at DATETIME,
    CHECK ((format IS NULL AND name IS NOT NULL AND CHAR_LENGTH(TRIM(name)) BETWEEN 1 AND 100
            AND deck_title IS NOT NULL AND deck_style IS NOT NULL AND status IS NULL
            AND error_message IS NULL AND finished_at IS NULL AND file_deleted_at IS NULL)
        OR (format IS NOT NULL AND status IS NOT NULL AND name IS NULL AND deck_title IS NULL
            AND deck_style IS NULL AND created_by IS NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE export_items (
    export_id BIGINT NOT NULL,
    position BIGINT NOT NULL,
    node_id BIGINT NOT NULL,
    PRIMARY KEY (export_id, position)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE materials (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    name VARCHAR(320) NOT NULL CHECK (CHAR_LENGTH(TRIM(name)) BETWEEN 1 AND 100),
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    asset_id BIGINT,
    deleted_at DATETIME,
    user_id BIGINT,
    format ENUM('png','jpeg'),
    storage_id VARCHAR(64) UNIQUE,
    width INT,
    height INT,
    byte_size BIGINT,
    thumbnail_bytes BIGINT,
    state ENUM('pending','approved','rejected'),
    CHECK ((asset_id IS NOT NULL AND user_id IS NULL AND format IS NULL AND storage_id IS NULL
            AND width IS NULL AND height IS NULL AND byte_size IS NULL AND thumbnail_bytes IS NULL AND state IS NULL)
        OR (asset_id IS NULL AND user_id IS NOT NULL AND format IS NOT NULL AND storage_id IS NOT NULL
            AND width IS NOT NULL AND height IS NOT NULL AND byte_size IS NOT NULL AND thumbnail_bytes IS NOT NULL
            AND state IS NOT NULL AND deleted_at IS NULL)),
    INDEX(state,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE deck_version_slides (
    version_id BIGINT NOT NULL,
    source_slide_id BIGINT NOT NULL,
    position BIGINT NOT NULL CHECK (position>0),
    title LONGTEXT NOT NULL,
    page_type LONGTEXT NOT NULL,
    required_text LONGTEXT NOT NULL,
    content LONGTEXT NOT NULL,
    local_style LONGTEXT NOT NULL,
    asset_id BIGINT,
    PRIMARY KEY(version_id,source_slide_id),
    UNIQUE(version_id,position)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE principals (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    name VARCHAR(320) NOT NULL,
    kind ENUM('cloud','archived') NOT NULL DEFAULT 'cloud',
    linked BOOLEAN NOT NULL DEFAULT TRUE,
    state ENUM('pending','approved','rejected'),
    registered_at DATETIME,
    CHECK (linked IN (0,1) AND (linked OR state IS NOT NULL)),
    CHECK (kind='cloud' OR state IS NULL),
    CHECK ((state IS NULL)=(registered_at IS NULL)),
    INDEX(state,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE cloud_sessions (
    token_hash VARBINARY(64) PRIMARY KEY,
    user_id BIGINT NOT NULL,
    expires_at BIGINT NOT NULL,
    INDEX(expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE decks (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    title LONGTEXT NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    style LONGTEXT NOT NULL DEFAULT (''),
    deleted_at DATETIME,
    purge_after DATETIME,
    purged_at DATETIME,
    owner_id BIGINT,
    invite_token_hash VARCHAR(320) NOT NULL UNIQUE DEFAULT (lower(hex(random_bytes(32)))),
    invite_permission VARCHAR(320) NOT NULL DEFAULT 'viewer' CHECK (invite_permission IN ('editor','viewer')),
    invite_expires_at BIGINT NOT NULL DEFAULT 0
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE deck_members (
    deck_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    permission VARCHAR(320) NOT NULL CHECK (permission IN ('editor','viewer')),
    PRIMARY KEY (deck_id,user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE event_log (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    actor_id BIGINT,
    target_id BIGINT,
    action VARCHAR(32) NOT NULL,
    CHECK ((target_id IS NULL AND action IN ('PAGE_ADDED','PAGE_DELETED','PAGE_RECOVERED','PAGE_RENAMED',
        'PAGE_MOVED','REQUIREMENTS_CHANGED','IMAGE_ADOPTED','IMAGE_UNADOPTED','VERSION_SAVED','PAGE_RESTORED'))
        OR (target_id IS NOT NULL AND actor_id IS NOT NULL AND action IN (
            'registration','login','upload','user_approved','user_rejected','image_approved','image_rejected'))),
    INDEX(action,id), INDEX(actor_id,id),
    slide_id BIGINT,
    page_number BIGINT CHECK (page_number>0),
    page_title LONGTEXT,
    version_id BIGINT,
    archived_deck_id BIGINT,
    archived_version_name LONGTEXT,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CHECK ((action='VERSION_SAVED' AND slide_id IS NULL
                AND (version_id IS NULL)<>(archived_deck_id IS NULL))
        OR (target_id IS NULL AND action<>'VERSION_SAVED' AND slide_id IS NOT NULL AND archived_deck_id IS NULL)
        OR (target_id IS NOT NULL AND slide_id IS NULL AND version_id IS NULL
            AND archived_deck_id IS NULL AND archived_version_name IS NULL)),
    CHECK (version_id IS NULL OR archived_version_name IS NULL),
    CHECK (slide_id IS NOT NULL OR (page_number IS NULL AND page_title IS NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE slide_requirements (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    slide_id BIGINT NOT NULL,
    revision BIGINT NOT NULL CHECK (revision>0),
    page_type LONGTEXT NOT NULL,
    required_text LONGTEXT NOT NULL,
    content LONGTEXT NOT NULL,
    local_style LONGTEXT NOT NULL,
    UNIQUE (slide_id,revision)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE slides (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    deck_id BIGINT NOT NULL,
    position BIGINT NOT NULL CHECK (position>0),
    title LONGTEXT NOT NULL,
    selected_node_id BIGINT,
    deleted_at DATETIME,
    requirements_revision BIGINT NOT NULL DEFAULT 1 CHECK (requirements_revision>0),
    purge_after DATETIME,
    purged_at DATETIME,
    edit_revision BIGINT NOT NULL DEFAULT 1 CHECK (edit_revision>0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE generation_jobs (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    requirements_id BIGINT,
    source_node_id BIGINT,
    retry_of_job_id BIGINT,
    project_style_at_submission LONGTEXT,
    instruction LONGTEXT,
    provider LONGTEXT NOT NULL,
    model LONGTEXT NOT NULL,
    image_size LONGTEXT,
    provider_task_id LONGTEXT,
    unit_price_cents BIGINT CHECK (unit_price_cents>=0),
    status VARCHAR(320) NOT NULL CHECK (status IN ('queued','running','succeeded','failed')),
    error_message LONGTEXT,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    started_at DATETIME,
    finished_at DATETIME,
    CHECK (CASE WHEN retry_of_job_id IS NULL THEN requirements_id IS NOT NULL AND instruction IS NOT NULL
           ELSE requirements_id IS NULL AND source_node_id IS NULL
             AND project_style_at_submission IS NULL AND instruction IS NULL END = 1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE image_nodes (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    own_asset_id BIGINT,
    job_id BIGINT UNIQUE,
    library_item_id BIGINT,
    requirements_id BIGINT,
    project_style_at_upload LONGTEXT,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    cleared_at DATETIME,
    deleted_at DATETIME,
    purge_after DATETIME,
    CHECK ((own_asset_id IS NULL)<>(library_item_id IS NULL)),
    CHECK ((job_id IS NULL)<>(requirements_id IS NULL)),
    CHECK (job_id IS NULL OR (library_item_id IS NULL AND project_style_at_upload IS NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE material_tags (
    material_id BIGINT NOT NULL,
    tag VARCHAR(320) NOT NULL CHECK (char_length(trim(tag)) BETWEEN 1 AND 40),
    position BIGINT NOT NULL CHECK (position>0),
    PRIMARY KEY (material_id,tag),
    UNIQUE (material_id,position)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

ALTER TABLE cloud_sessions ADD FOREIGN KEY (user_id) REFERENCES principals(id);
ALTER TABLE materials ADD FOREIGN KEY (user_id) REFERENCES principals(id);

ALTER TABLE export_items ADD FOREIGN KEY (export_id) REFERENCES snapshots(id);

ALTER TABLE export_items ADD FOREIGN KEY (node_id) REFERENCES image_nodes(id);

ALTER TABLE materials ADD FOREIGN KEY (asset_id) REFERENCES assets(id);

ALTER TABLE deck_version_slides ADD FOREIGN KEY (version_id) REFERENCES snapshots(id) ON DELETE CASCADE;

ALTER TABLE deck_version_slides ADD FOREIGN KEY (source_slide_id) REFERENCES slides(id);

ALTER TABLE deck_version_slides ADD FOREIGN KEY (asset_id) REFERENCES assets(id);

ALTER TABLE decks ADD FOREIGN KEY (owner_id) REFERENCES principals(id);

ALTER TABLE deck_members ADD FOREIGN KEY (deck_id) REFERENCES decks(id);

ALTER TABLE deck_members ADD FOREIGN KEY (user_id) REFERENCES principals(id);

ALTER TABLE snapshots ADD FOREIGN KEY (deck_id) REFERENCES decks(id);

ALTER TABLE snapshots ADD FOREIGN KEY (created_by) REFERENCES principals(id);

ALTER TABLE event_log ADD FOREIGN KEY (actor_id) REFERENCES principals(id);

ALTER TABLE event_log ADD FOREIGN KEY (slide_id) REFERENCES slides(id);

ALTER TABLE event_log ADD FOREIGN KEY (version_id) REFERENCES snapshots(id);

ALTER TABLE event_log ADD FOREIGN KEY (archived_deck_id) REFERENCES decks(id);

ALTER TABLE slide_requirements ADD FOREIGN KEY (slide_id) REFERENCES slides(id);

ALTER TABLE slides ADD FOREIGN KEY (deck_id) REFERENCES decks(id);

ALTER TABLE slides ADD FOREIGN KEY (selected_node_id) REFERENCES image_nodes(id);

ALTER TABLE generation_jobs ADD FOREIGN KEY (requirements_id) REFERENCES slide_requirements(id);

ALTER TABLE generation_jobs ADD FOREIGN KEY (source_node_id) REFERENCES image_nodes(id);

ALTER TABLE generation_jobs ADD FOREIGN KEY (retry_of_job_id) REFERENCES generation_jobs(id);

ALTER TABLE image_nodes ADD FOREIGN KEY (own_asset_id) REFERENCES assets(id);

ALTER TABLE image_nodes ADD FOREIGN KEY (library_item_id) REFERENCES materials(id);

ALTER TABLE image_nodes ADD FOREIGN KEY (requirements_id) REFERENCES slide_requirements(id);

ALTER TABLE material_tags ADD FOREIGN KEY (material_id) REFERENCES materials(id) ON DELETE CASCADE;

CREATE INDEX export_items_by_node ON export_items(node_id);

CREATE INDEX deck_version_assets ON deck_version_slides(asset_id);

CREATE UNIQUE INDEX workbench_cloud_email ON principals ((IF(kind='cloud',lower(name),NULL)));

CREATE INDEX decks_by_owner ON decks(owner_id);

CREATE INDEX trash_deck_deadline ON decks(purge_after);

CREATE INDEX memberships_by_user ON deck_members(user_id,deck_id);

CREATE INDEX snapshots_by_deck ON snapshots(deck_id,id DESC);

CREATE INDEX project_activity_by_slide ON event_log(slide_id,id DESC);

CREATE INDEX project_activity_by_version ON event_log(version_id);

CREATE INDEX project_activity_by_archived_deck ON event_log(archived_deck_id);

CREATE UNIQUE INDEX active_slide_position ON slides(deck_id, (IF(deleted_at IS NULL,position,NULL)));

CREATE INDEX trash_slide_deadline ON slides(purge_after);

CREATE INDEX jobs_by_requirements ON generation_jobs(requirements_id,id);

CREATE INDEX jobs_by_retry ON generation_jobs(retry_of_job_id);

CREATE INDEX nodes_by_requirements ON image_nodes(requirements_id,id);

CREATE INDEX nodes_by_library_item ON image_nodes(library_item_id);

CREATE INDEX trash_node_deadline ON image_nodes(purge_after);

CREATE INDEX active_asset_nodes ON image_nodes(own_asset_id);

-- Business interfaces expose only the columns and rows of each subtype.
CREATE VIEW workbench_identities AS
SELECT id,name,kind FROM principals WHERE linked=1 WITH CASCADED CHECK OPTION;

CREATE VIEW cloud_users AS
SELECT id,name AS email,state,registered_at AS created_at FROM principals
WHERE state IS NOT NULL WITH CASCADED CHECK OPTION;

CREATE VIEW deck_versions AS
SELECT id,deck_id,name,deck_title,deck_style,created_by,created_at FROM snapshots
WHERE format IS NULL WITH CASCADED CHECK OPTION;

CREATE VIEW exports AS
SELECT id,deck_id,format,status,error_message,created_at,finished_at,file_deleted_at FROM snapshots
WHERE format IS NOT NULL WITH CASCADED CHECK OPTION;

CREATE VIEW library_items AS
SELECT id,asset_id,name,created_at,deleted_at FROM materials WHERE asset_id IS NOT NULL WITH CASCADED CHECK OPTION;

CREATE VIEW images AS
SELECT id,user_id,name,format,storage_id,width,height,byte_size,thumbnail_bytes,created_at,state
FROM materials WHERE asset_id IS NULL WITH CASCADED CHECK OPTION;

CREATE VIEW project_activity AS
SELECT id,actor_id,action,slide_id,page_number,page_title,version_id,archived_deck_id,archived_version_name,created_at
FROM event_log WHERE target_id IS NULL WITH CASCADED CHECK OPTION;

CREATE VIEW audit_log AS
SELECT id,actor_id,action AS event_type,target_id,created_at AS happened_at
FROM event_log WHERE target_id IS NOT NULL WITH CASCADED CHECK OPTION;

CREATE VIEW slide_details AS
SELECT s.*, r.page_type, r.required_text, r.content, r.local_style, r.id AS requirements_id
FROM slides s JOIN slide_requirements r ON r.slide_id=s.id AND r.revision=s.requirements_revision;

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

CREATE ALGORITHM=TEMPTABLE VIEW image_node_details AS
SELECT n.id,COALESCE(r.slide_id,j.slide_id) AS slide_id,COALESCE(n.own_asset_id,l.asset_id) AS asset_id,
    n.job_id,n.library_item_id,n.created_at,n.cleared_at,n.deleted_at,n.purge_after,
    CASE WHEN r.id IS NOT NULL THEN json_object('revision',r.revision,'page_type',r.page_type,
        'required_text',r.required_text,'content',r.content,'local_style',r.local_style,
        'style',n.project_style_at_upload) END AS requirements_snapshot_json
FROM image_nodes n LEFT JOIN slide_requirements r ON r.id=n.requirements_id
LEFT JOIN generation_job_details j ON j.id=n.job_id LEFT JOIN library_items l ON l.id=n.library_item_id;

CREATE ALGORITHM=TEMPTABLE VIEW project_activity_details AS
SELECT a.id,COALESCE(s.deck_id,v.deck_id,a.archived_deck_id) AS deck_id,a.actor_id,a.action,
    a.slide_id,a.page_number,a.page_title,a.version_id,COALESCE(v.name,a.archived_version_name) AS version_name,
    a.created_at
FROM project_activity a LEFT JOIN slides s ON s.id=a.slide_id LEFT JOIN deck_versions v ON v.id=a.version_id;

CREATE INDEX materials_by_tag ON material_tags(tag,material_id);

CREATE VIEW library_item_details AS
SELECT l.*,(SELECT concat('[',coalesce(group_concat(json_quote(t.tag) ORDER BY t.position),''),']')
    FROM material_tags t WHERE t.material_id=l.id) AS tags_json
FROM library_items l;

CREATE INDEX queued_jobs ON generation_jobs(status,id);

CREATE INDEX queued_exports ON snapshots(status,id);

DELIMITER $$
CREATE TRIGGER immutable_library_asset BEFORE UPDATE ON materials FOR EACH ROW
BEGIN
    IF NOT (OLD.asset_id <=> NEW.asset_id) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Library assets are immutable';
    END IF;
END$$

CREATE TRIGGER archive_deleted_version_activity BEFORE DELETE ON snapshots FOR EACH ROW
BEGIN
    UPDATE event_log
    SET archived_version_name=OLD.name,
        archived_deck_id=CASE WHEN slide_id IS NULL THEN OLD.deck_id END,
        version_id=NULL
    WHERE version_id=OLD.id;
END$$

CREATE TRIGGER validate_slide_revision BEFORE UPDATE ON slides FOR EACH ROW
BEGIN
    IF NEW.requirements_revision <> OLD.requirements_revision AND NOT EXISTS (
        SELECT 1 FROM slide_requirements WHERE slide_id=NEW.id AND revision=NEW.requirements_revision)
    THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Unknown requirements revision';
    END IF;
END$$

CREATE TRIGGER advance_slide_edit_revision
BEFORE UPDATE ON slides FOR EACH ROW
BEGIN
    IF NOT (OLD.title <=> NEW.title) OR NOT (OLD.requirements_revision <=> NEW.requirements_revision)
    OR NOT (OLD.selected_node_id <=> NEW.selected_node_id) OR NOT (OLD.deleted_at <=> NEW.deleted_at) THEN
        SET NEW.edit_revision=OLD.edit_revision+1;
    END IF;
END$$

CREATE TRIGGER select_image_from_slide BEFORE UPDATE ON slides FOR EACH ROW
BEGIN
    IF NEW.selected_node_id IS NOT NULL AND NOT EXISTS (
    SELECT 1 FROM image_node_details WHERE id=NEW.selected_node_id AND slide_id=NEW.id) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Selected image must belong to the same slide';
    END IF;
END$$

CREATE TRIGGER insert_selected_image_from_slide BEFORE INSERT ON slides FOR EACH ROW
BEGIN
    IF NEW.selected_node_id IS NOT NULL THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='A new slide cannot start with a selected image';
    END IF;
END$$

CREATE TRIGGER immutable_slide_requirements BEFORE UPDATE ON slide_requirements FOR EACH ROW
BEGIN
    IF TRUE THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Page requirements history is immutable';
    END IF;
END$$

CREATE TRIGGER job_source_page BEFORE INSERT ON generation_jobs FOR EACH ROW
BEGIN
    IF NEW.source_node_id IS NOT NULL AND NOT EXISTS (
    SELECT 1 FROM slide_requirements r JOIN image_node_details n ON n.slide_id=r.slide_id
    WHERE r.id=NEW.requirements_id AND n.id=NEW.source_node_id) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Source image must belong to the same slide';
    END IF;
END$$

CREATE TRIGGER node_job_input BEFORE INSERT ON image_nodes FOR EACH ROW
BEGIN
    IF NEW.job_id IS NOT NULL AND NOT EXISTS (
    SELECT 1 FROM generation_jobs WHERE id=NEW.job_id AND status='running') THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Result image requires a running job';
    END IF;
END$$

CREATE TRIGGER node_library_asset BEFORE INSERT ON image_nodes FOR EACH ROW
BEGIN
    IF NEW.library_item_id IS NOT NULL AND NOT EXISTS (
    SELECT 1 FROM library_items WHERE id=NEW.library_item_id AND deleted_at IS NULL) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Library image must use an available material';
    END IF;
END$$

CREATE TRIGGER immutable_image_node BEFORE UPDATE ON image_nodes FOR EACH ROW
BEGIN
    IF NOT (OLD.id <=> NEW.id) OR NOT (OLD.own_asset_id <=> NEW.own_asset_id) OR NOT (OLD.job_id <=> NEW.job_id) OR NOT (OLD.library_item_id <=> NEW.library_item_id) OR NOT (OLD.requirements_id <=> NEW.requirements_id) OR NOT (OLD.project_style_at_upload <=> NEW.project_style_at_upload) OR NOT (OLD.created_at <=> NEW.created_at) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Image node history is immutable';
    END IF;
END$$

CREATE TRIGGER immutable_job_input BEFORE UPDATE ON generation_jobs FOR EACH ROW
BEGIN
    IF NOT (OLD.id <=> NEW.id) OR NOT (OLD.requirements_id <=> NEW.requirements_id) OR NOT (OLD.source_node_id <=> NEW.source_node_id) OR NOT (OLD.retry_of_job_id <=> NEW.retry_of_job_id) OR NOT (OLD.project_style_at_submission <=> NEW.project_style_at_submission) OR NOT (OLD.instruction <=> NEW.instruction) OR NOT (OLD.provider <=> NEW.provider) OR NOT (OLD.model <=> NEW.model) OR NOT (OLD.image_size <=> NEW.image_size) OR NOT (OLD.unit_price_cents <=> NEW.unit_price_cents) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Job inputs are immutable';
    END IF;
END$$

CREATE TRIGGER successful_job_result BEFORE UPDATE ON generation_jobs FOR EACH ROW
BEGIN
    IF NEW.status='succeeded' AND NOT EXISTS (SELECT 1 FROM image_nodes WHERE job_id=NEW.id) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Successful jobs require a result image';
    END IF;
END$$

CREATE TRIGGER check_version_page BEFORE INSERT ON deck_version_slides FOR EACH ROW
BEGIN
    IF NOT EXISTS (SELECT 1 FROM deck_versions v JOIN slides p ON p.deck_id=v.deck_id
                   WHERE v.id=NEW.version_id AND p.id=NEW.source_slide_id) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Expected a version and page of the same project';
    END IF;
END$$

CREATE TRIGGER check_event_version BEFORE INSERT ON event_log FOR EACH ROW
BEGIN
    IF NEW.version_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM deck_versions WHERE id=NEW.version_id) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Invalid version reference';
    END IF;
END$$

CREATE TRIGGER export_node_deck BEFORE INSERT ON export_items FOR EACH ROW
BEGIN
    IF NOT EXISTS (
    SELECT 1 FROM image_node_details n JOIN slides s ON s.id=n.slide_id JOIN exports e ON e.deck_id=s.deck_id
    WHERE n.id=NEW.node_id AND e.id=NEW.export_id) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Export node does not belong to deck';
    END IF;
END$$

CREATE TRIGGER generation_jobs_initial_status BEFORE INSERT ON generation_jobs FOR EACH ROW
BEGIN
    IF NEW.status <> 'queued' THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Generation jobs must start queued';
    END IF;
END$$

CREATE TRIGGER generation_jobs_transition BEFORE UPDATE ON generation_jobs FOR EACH ROW
BEGIN
    IF OLD.status <> NEW.status AND NOT (
    (OLD.status='queued' AND NEW.status='running') OR
    (OLD.status='running' AND NEW.status IN ('succeeded','failed'))
) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Invalid generation job transition';
    END IF;
END$$

CREATE TRIGGER exports_initial_status BEFORE INSERT ON snapshots FOR EACH ROW
BEGIN
    IF NEW.format IS NOT NULL AND NEW.status <> 'queued' THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Exports must start queued';
    END IF;
END$$

CREATE TRIGGER exports_transition BEFORE UPDATE ON snapshots FOR EACH ROW
BEGIN
    IF NOT (NEW.format <=> OLD.format) OR NEW.deck_id<>OLD.deck_id THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Snapshot type and project are immutable';
    END IF;
    IF OLD.status <> NEW.status AND NOT (
    (OLD.status='queued' AND NEW.status='running') OR
    (OLD.status='running' AND NEW.status IN ('succeeded','failed'))
) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Invalid export transition';
    END IF;
END$$

CREATE FUNCTION approval_rate(accepted BIGINT, decided BIGINT)
RETURNS DECIMAL(5,2) DETERMINISTIC NO SQL
RETURN COALESCE(ROUND(100.0 * accepted / NULLIF(decided,0),2),0)$$

CREATE PROCEDURE review_submission(IN reviewer BIGINT, IN category VARCHAR(16),
                                   IN subject_id BIGINT, IN decision VARCHAR(16))
SQL SECURITY INVOKER
BEGIN
    DECLARE EXIT HANDLER FOR SQLEXCEPTION
    BEGIN
        ROLLBACK;
        RESIGNAL;
    END;
    START TRANSACTION;
    IF decision IS NULL OR decision NOT IN ('approved','rejected') THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Invalid decision';
    END IF;
    IF category='user' THEN
        UPDATE cloud_users SET state=decision WHERE id=subject_id AND state='pending' AND id<>reviewer;
    ELSEIF category='image' THEN
        UPDATE images SET state=decision WHERE id=subject_id AND state='pending';
    ELSE
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Invalid category';
    END IF;
    IF ROW_COUNT()<>1 THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Already reviewed or missing';
    END IF;
    INSERT INTO audit_log(actor_id,event_type,target_id) VALUES(reviewer,CONCAT(category,'_',decision),subject_id);
    COMMIT;
END$$

CREATE TRIGGER user_application AFTER INSERT ON principals FOR EACH ROW
BEGIN
    IF NEW.state IS NOT NULL THEN
        INSERT INTO audit_log(actor_id,event_type,target_id) VALUES(NEW.id,'registration',NEW.id);
    END IF;
END$$

CREATE TRIGGER identity_registration AFTER UPDATE ON principals FOR EACH ROW
BEGIN
    IF OLD.state IS NULL AND NEW.state IS NOT NULL THEN
        INSERT INTO audit_log(actor_id,event_type,target_id) VALUES(NEW.id,'registration',NEW.id);
    END IF;
END$$

CREATE TRIGGER image_submission AFTER INSERT ON materials FOR EACH ROW
BEGIN
    IF NEW.user_id IS NOT NULL THEN
        INSERT INTO audit_log(actor_id,event_type,target_id) VALUES(NEW.user_id,'upload',NEW.id);
    END IF;
END$$

CREATE TRIGGER session_login AFTER INSERT ON cloud_sessions FOR EACH ROW
INSERT INTO audit_log(actor_id,event_type,target_id) VALUES(NEW.user_id,'login',NEW.user_id)$$
DELIMITER ;
