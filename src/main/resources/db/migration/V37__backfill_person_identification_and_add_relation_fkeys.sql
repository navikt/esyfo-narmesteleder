-- Catch-up seed and foreign keys (migration C in the plan on #732). Runs only after #919 is rolled out in production:
-- from then on every writer registers persons before it writes a relation, so no new relation fnr without an ident appears.
-- Old pods wrote relations without idents between the seed in V36 and that rollout. They wrote the person row in the same
-- transaction as the relation, so only the idents are missing (production had 0 relation fnr without a person row).

-- Locks are taken in the writers' order: person_identification, then narmeste_leder. The Leesah ingestion registers
-- persons before it writes relations, so another order can deadlock with it. Reads are never blocked.
-- The lock timeout limits each lock wait below, not the total pause for writers that queue behind a held lock.
-- When a long write transaction is in the way, the migration fails and rolls back instead of blocking writes; the old
-- pods keep running, and the migration runs again at the next start.
SET LOCAL lock_timeout = '5s';

-- The only full read of narmeste_leder. It takes no lock that blocks writes, and the result is small.
CREATE TEMPORARY TABLE relation_fnr_without_ident ON COMMIT DROP AS
SELECT r.fnr
FROM (SELECT sykmeldt_fnr AS fnr FROM narmeste_leder
      UNION
      SELECT narmeste_leder_fnr FROM narmeste_leder) r
WHERE NOT EXISTS (SELECT 1 FROM person_identification i WHERE i.fnr = r.fnr);

-- From here until the commit no other transaction writes idents, so the checks below see every ident.
LOCK TABLE person_identification IN SHARE ROW EXCLUSIVE MODE;

-- An fnr that a running pod registered in the meantime is skipped. Each person still has at most one ident,
-- equal to person.fnr, until the pdl.aktor-v2 consumer merges persons (#924).
INSERT INTO person_identification (fnr, person_id)
SELECT p.fnr, p.id
FROM relation_fnr_without_ident c
JOIN person p ON p.fnr = c.fnr
WHERE NOT EXISTS (SELECT 1 FROM person_identification i WHERE i.fnr = p.fnr)
  AND NOT EXISTS (SELECT 1 FROM person_identification i WHERE i.person_id = p.id)
ORDER BY p.fnr;

LOCK TABLE narmeste_leder IN SHARE ROW EXCLUSIVE MODE;

-- NOT VALID checks new rows and changed fnr columns only. Existing rows are validated in migration C2 (#924),
-- after the orphan check returns 0 in production.
ALTER TABLE narmeste_leder
    ADD CONSTRAINT narmeste_leder_sykmeldt_fnr_fkey
        FOREIGN KEY (sykmeldt_fnr) REFERENCES person_identification (fnr) NOT VALID,
    ADD CONSTRAINT narmeste_leder_narmeste_leder_fnr_fkey
        FOREIGN KEY (narmeste_leder_fnr) REFERENCES person_identification (fnr) NOT VALID;
