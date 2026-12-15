CREATE INDEX queued_jobs ON generation_jobs(id) WHERE status='queued';
--
CREATE INDEX queued_exports ON exports(id) WHERE status='queued';
--
CREATE TRIGGER generation_jobs_initial_status BEFORE INSERT ON generation_jobs
WHEN NEW.status <> 'queued'
BEGIN
    SELECT RAISE(ABORT, 'Generation jobs must start queued');
END;
--
CREATE TRIGGER generation_jobs_transition BEFORE UPDATE OF status ON generation_jobs
WHEN OLD.status <> NEW.status AND NOT (
    (OLD.status='queued' AND NEW.status='running') OR
    (OLD.status='running' AND NEW.status IN ('succeeded','failed'))
)
BEGIN
    SELECT RAISE(ABORT, 'Invalid generation job transition');
END;
--
CREATE TRIGGER exports_initial_status BEFORE INSERT ON exports
WHEN NEW.status <> 'queued'
BEGIN
    SELECT RAISE(ABORT, 'Exports must start queued');
END;
--
CREATE TRIGGER exports_transition BEFORE UPDATE OF status ON exports
WHEN OLD.status <> NEW.status AND NOT (
    (OLD.status='queued' AND NEW.status='running') OR
    (OLD.status='running' AND NEW.status IN ('succeeded','failed'))
)
BEGIN
    SELECT RAISE(ABORT, 'Invalid export transition');
END;
