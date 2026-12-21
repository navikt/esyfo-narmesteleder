CREATE TABLE leesah_mirror_checkpoint (
    source_partition integer PRIMARY KEY,
    last_offset bigint NOT NULL
);

CREATE TABLE leesah_outbox (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    record_key text NOT NULL,
    payload bytea,
    target_partition integer NOT NULL CHECK (target_partition BETWEEN 0 AND 2),
    state varchar(16) NOT NULL DEFAULT 'READY' CHECK (state IN ('READY', 'CLAIMED', 'SENT', 'FAILED')),
    attempt integer NOT NULL DEFAULT 0 CHECK (attempt BETWEEN 0 AND 10),
    next_attempt_time timestamptz NOT NULL DEFAULT now(),
    claim_token uuid,
    created_at timestamptz NOT NULL DEFAULT now(),
    sent_at timestamptz,
    last_failure varchar(32),
    CHECK ((state = 'CLAIMED') = (claim_token IS NOT NULL)),
    CHECK ((state = 'SENT') = (sent_at IS NOT NULL))
);

CREATE UNIQUE INDEX leesah_outbox_claim ON leesah_outbox (target_partition) WHERE state = 'CLAIMED';
CREATE INDEX leesah_outbox_due ON leesah_outbox (target_partition, next_attempt_time, id) WHERE state = 'READY';
CREATE INDEX leesah_outbox_predecessor ON leesah_outbox (record_key, id) WHERE state <> 'SENT';
CREATE INDEX leesah_outbox_cleanup ON leesah_outbox (sent_at, id) WHERE state = 'SENT';
