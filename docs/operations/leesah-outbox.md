# Leesah mirror outbox

`kafka.leesahOutbox.enabled` defaults to `false`. It selects either the direct
mirror or the transactional mirror and its workers. Do not run the two modes
concurrently. The topic, UUID string key and nullable UTF-8 JSON value are
[unchanged](../kafka/syfo-narmesteleder-leesah.md).

## Before enabling

1. Confirm that the source routes each key consistently, and that the output
   still has three partitions and uses Kafka's default string-key routing.
   Verify transactional-ID access for the cluster's configured prefix with
   suffixes `-0`, `-1`, `-2`. Never include pod identity. Check the broker
   transaction protocol and reproduce delayed-writer takeover on the target
   platform with both reader isolation levels. The topic ACL alone is not
   evidence. Do not enable if an old producer can append after its successor.
2. Check catch-up capacity with production-shaped load: each claim opens a
   fresh transactional producer. Confirm access, storage capacity, backups
   and approval for the extra copy of personal data. Only `SENT` rows are
   deleted, 180 days after `sent_at`, up to 1,000 per pod per minute while
   enabled. Review unresolved rows promptly. Do not log or export payloads.
3. Arrange a non-overlapping handoff. Stop and drain the direct mirror,
   verify the group's committed offsets against completed publications and
   confirm no direct producer is still running. Before first start, establish
   `leesah_mirror_checkpoint.last_offset` per source partition at the last
   position already handled (next committed offset minus one) using approved
   database access. An absent checkpoint accepts the first delivered offset;
   use that only for a new stream or verified group position. Never rewind a
   live checkpoint or skip unhandled input. Start all pods in outbox mode
   with the existing group; check source lag, queue age and successful sends.
4. If publication fails, keep durable work and fix forward. Do not switch
   back to the direct producer while any delivery is outstanding. A rollback
   requires quiescent input, an empty unsent queue, stopped publishers and
   verified offsets. Preserve cleanup of retained rows if disabling the job.

## Monitoring

All pods observe the same database. Use `max`, not `sum`, for
`syfo_narmesteleder_leesah_outbox_pending` (ready or claimed) and `_failed`.
Age is measured from the oldest unresolved `created_at`, not the latest retry.
`LeesahOutboxFailed` signals manual recovery, `LeesahOutboxOverdue` sustained
delay, and `LeesahOutboxStatsStalled` stale snapshots. Metrics are absent
when disabled. Check `_attempts_total` by outcome, `_reclaimed_total`,
`_delivery_duration_seconds` and background-loop failures, including
`leesah-outbox-cleanup`. Check broker access and transaction configuration
before restarting a failing publisher. A partition-count mismatch is a stop
condition, not a reason to change routing.

## Recovery

An attempt reserves one partition for two minutes. A new claimant fences
older producers before rechecking its database token. A lost acknowledgement
can duplicate the committed event. `UNKNOWN` does not mean Kafka rejected it.
Transient errors back off with jitter. After ten attempts, including an expired
tenth lease, the row becomes `FAILED`. Only newer records for that key wait.

After correcting the cause, use approved database access. Inspect only the
technical row ID, state, attempt count, timestamps and failure category.
Bind the selected numeric ID and require exactly one affected row:

```sql
UPDATE leesah_outbox
SET state = 'READY', attempt = 0, next_attempt_time = clock_timestamp(), last_failure = NULL
WHERE id = ? AND state = 'FAILED' AND claim_token IS NULL;
```

Watch that row reach `SENT` and the backlog drain before continuing. Never
insert a replacement row, skip a predecessor, replay `SENT` history, or use
an input offset reset to repair publication. A tombstone must remain a Kafka
null, not the JSON string `null`.
