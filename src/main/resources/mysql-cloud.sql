CREATE TABLE cloud_users (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    email VARCHAR(320) NOT NULL UNIQUE,
    state ENUM('pending','approved','rejected') NOT NULL DEFAULT 'pending',
    created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
    INDEX(state,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE cloud_sessions (
    token_hash VARBINARY(64) PRIMARY KEY,
    user_id BIGINT NOT NULL,
    expires_at BIGINT NOT NULL,
    FOREIGN KEY(user_id) REFERENCES cloud_users(id),
    INDEX(expires_at)
) ENGINE=InnoDB;

CREATE TABLE images (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    name VARCHAR(320) NOT NULL,
    tags_json JSON NOT NULL,
    format ENUM('png','jpeg') NOT NULL,
    storage_id VARCHAR(64) NOT NULL UNIQUE,
    width INT NOT NULL, height INT NOT NULL,
    byte_size BIGINT NOT NULL, thumbnail_bytes BIGINT NOT NULL,
    created_at DATETIME(3) DEFAULT CURRENT_TIMESTAMP(3),
    state ENUM('pending','approved','rejected') NOT NULL DEFAULT 'pending',
    FOREIGN KEY(user_id) REFERENCES cloud_users(id),
    INDEX(state,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE audit_log (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    actor_id BIGINT NOT NULL,
    event_type VARCHAR(32) NOT NULL,
    target_id BIGINT NOT NULL,
    happened_at DATETIME DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY(actor_id) REFERENCES cloud_users(id),
    INDEX(event_type,id), INDEX(actor_id,id)
) ENGINE=InnoDB;

DELIMITER $$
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

CREATE TRIGGER user_application AFTER INSERT ON cloud_users FOR EACH ROW
INSERT INTO audit_log(actor_id,event_type,target_id) VALUES(NEW.id,'registration',NEW.id)$$
CREATE TRIGGER image_submission AFTER INSERT ON images FOR EACH ROW
INSERT INTO audit_log(actor_id,event_type,target_id) VALUES(NEW.user_id,'upload',NEW.id)$$
CREATE TRIGGER session_login AFTER INSERT ON cloud_sessions FOR EACH ROW
INSERT INTO audit_log(actor_id,event_type,target_id) VALUES(NEW.user_id,'login',NEW.user_id)$$
DELIMITER ;
