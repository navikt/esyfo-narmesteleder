-- The sykmeldingsregister tables from V34 store the fnr as received instead of person_id (#809, plan on #732).
-- Without a foreign key to person, merging or splitting persons in the pdl.aktor-v2 consumer (#924) never touches them.
-- Both tables are empty: nothing writes to them yet, so the new NOT NULL column needs no default.

-- Dropping person_id also drops its foreign key and its index. Dropping the foreign key needs an ACCESS EXCLUSIVE lock
-- on person, so reads and writes on person queue behind the migration until commit. person is locked first, and the
-- two empty tables without waiting, so the migration never waits for a lock while it holds person and cannot deadlock
-- with a query that reads person and these tables. The lock timeout limits the wait for person to 5 s. When a lock is
-- not available, the migration fails and rolls back; the old pods keep running, and it runs again at the next start.
SET LOCAL lock_timeout = '5s';
LOCK TABLE person IN ACCESS EXCLUSIVE MODE;
LOCK TABLE sykmelding, narmesteleder_confirmation IN ACCESS EXCLUSIVE MODE NOWAIT;

ALTER TABLE sykmelding
    DROP COLUMN person_id;

CREATE INDEX sykmelding_fnr_orgnummer_max_tom_idx ON sykmelding (fnr, orgnummer, max_tom);

ALTER TABLE narmesteleder_confirmation
    DROP COLUMN person_id,
    ADD COLUMN fnr VARCHAR(11) NOT NULL;

CREATE INDEX narmesteleder_confirmation_fnr_orgnummer_idx ON narmesteleder_confirmation (fnr, orgnummer);
