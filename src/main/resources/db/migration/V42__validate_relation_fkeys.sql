-- Validates the foreign keys V37 added as NOT VALID (#924). Deploy only when no relation fnr lacks an ident.
-- Takes SHARE UPDATE EXCLUSIVE on narmeste_leder and ROW SHARE on person_identification, so reads and writes continue.
SET LOCAL lock_timeout = '5s';

ALTER TABLE narmeste_leder
    VALIDATE CONSTRAINT narmeste_leder_sykmeldt_fnr_fkey,
    VALIDATE CONSTRAINT narmeste_leder_narmeste_leder_fnr_fkey;
