-- Name lookups resolve fnr -> person_id through person_identification; this covering index keeps
-- that step index-only, since the primary key on fnr does not include person_id. The DROP
-- replaces an INVALID index left by a failed concurrent build.
DROP INDEX CONCURRENTLY IF EXISTS person_identification_fnr_person_idx;
CREATE INDEX CONCURRENTLY IF NOT EXISTS person_identification_fnr_person_idx
    ON person_identification (fnr) INCLUDE (person_id);
