ALTER TABLE person
    ADD COLUMN ident_event_offset BIGINT,
    DROP COLUMN ident_event_at;

COMMENT ON COLUMN person.ident_event_offset IS 'Offset of the newest pdl.aktor-v2 record that changed this person';
