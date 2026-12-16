-- Validates the relation foreign keys from V37 (migration C2 in the plan on #732, #924). Merge only after the orphan check
-- in production returns 0: every narmeste_leder fnr has a row in person_identification.
--
-- VALIDATE CONSTRAINT takes a SHARE UPDATE EXCLUSIVE lock on narmeste_leder and a ROW SHARE lock on person_identification
-- (PostgreSQL docs, ALTER TABLE notes). Neither conflicts with the locks that reads and writes take, so the old pods keep
-- reading and writing during both scans. They conflict with VACUUM, ANALYZE, CREATE INDEX and most DDL: such a command
-- waits until this migration commits, and a read or write that needs a lock conflicting with the waiting command queues
-- behind it. The lock timeout limits each lock wait to 5 s, not the time the scans take. When a lock is not available,
-- or a relation fnr has no ident, the migration fails and rolls back; the old pods keep running, and it runs again at the
-- next start.
SET LOCAL lock_timeout = '5s';

ALTER TABLE narmeste_leder
    VALIDATE CONSTRAINT narmeste_leder_sykmeldt_fnr_fkey,
    VALIDATE CONSTRAINT narmeste_leder_narmeste_leder_fnr_fkey;
