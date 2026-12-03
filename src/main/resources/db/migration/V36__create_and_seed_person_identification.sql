-- Person ident register (migration A in the plan on #732). The person module will be the only writer.
-- Existing code ignores the new table and view. Relations that old pods write after the seed are caught up later.
-- The changes to person come last, so the exclusive lock on person lasts only until the commit.

-- The primary key is added after the seed, because building it once is faster than updating it row by row.
CREATE TABLE person_identification
(
    fnr        VARCHAR(11)              NOT NULL,
    person_id  UUID                     NOT NULL,
    historical BOOLEAN                  NOT NULL DEFAULT false,
    created    TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT now(),
    updated    TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT now()
);

-- Every person is a relation fnr and every relation fnr has a person: only the Leesah ingestion inserts persons,
-- in the same transaction as the relation, and nothing deletes relations or persons.
-- So each person gets its fnr as its current ident. The pdl.aktor-v2 consumer merges persons later.
INSERT INTO person_identification (fnr, person_id)
SELECT fnr, id
FROM person;

ALTER TABLE person_identification
    ADD CONSTRAINT person_identification_pkey PRIMARY KEY (fnr);
CREATE INDEX person_identification_person_id_idx ON person_identification (person_id) INCLUDE (fnr, historical);
CREATE UNIQUE INDEX person_identification_one_current_per_person_idx ON person_identification (person_id) WHERE NOT historical;

CREATE TRIGGER update_person_identification_updated
    BEFORE UPDATE
    ON person_identification
    FOR EACH ROW
EXECUTE FUNCTION update_updated_column();

-- Other modules read only this view. Each fnr gets one row per fnr of the same person, including itself.
-- historical describes alias, not fnr.
CREATE VIEW person_identification_alias AS
SELECT q.fnr, a.fnr AS alias, a.person_id, a.historical
FROM person_identification q
JOIN person_identification a ON a.person_id = q.person_id;

-- person.fnr is dropped when no code uses it. Persons created from pdl.aktor-v2 will have no fnr.
ALTER TABLE person ALTER COLUMN fnr DROP NOT NULL;
-- Record time of the newest applied pdl.aktor-v2 event. Guards against stale events when the consumer reads from earliest.
ALTER TABLE person ADD COLUMN ident_event_at TIMESTAMP WITH TIME ZONE;

ALTER TABLE person_identification
    ADD CONSTRAINT person_identification_person_fkey FOREIGN KEY (person_id) REFERENCES person (id);
