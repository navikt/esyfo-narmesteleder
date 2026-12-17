-- Name lookups will join on person.id instead of person.fnr; this covering index keeps them
-- index-only, like person_fnr_names_idx does for fnr. The DROP replaces an INVALID index left
-- by a failed concurrent build.
DROP INDEX CONCURRENTLY IF EXISTS person_id_names_idx;
CREATE INDEX CONCURRENTLY IF NOT EXISTS person_id_names_idx
    ON person (id) INCLUDE (fornavn, mellomnavn, etternavn);
