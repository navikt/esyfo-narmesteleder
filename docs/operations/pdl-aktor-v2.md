# `pdl.aktor-v2`: turning on, following and rebuilding

`PdlAktorConsumer` applies PDL's ident sets to `person` and
`person_identification` (see [data flow](../data-flow.md#ident-sets-from-pdlaktor-v2)).
It runs on every pod, but the topic has one partition, so one pod reads it.

Run SQL in production through `nais cloudsql psql` and select only counts:
never `fnr` columns or `pg_stat_activity.query`. Personal access is read-only;
the `UPDATE`s below need write access.

## Turn on and off

Set `person.aktorConsumer.enabled` in `application-<cluster>.conf` and deploy.
Turning it off keeps the group's committed offsets, so it resumes where it
stopped. Never move the group's offsets back.

The first read starts with every offset `NULL`, so it has the same
wrong-merge risk as a rebuild: see [Rebuild](#rebuild). Follow the lag until
it is about 0.

## Follow a read

- Lag: `kafka_consumergroup_group_lag{topic="pdl.aktor-v2", group="<groupId>"}`
  from Nais. A first read is probably more than 10 million records and takes
  hours. Alerts: #946.
- `syfo_narmesteleder_pdl_aktor_record_total{outcome}`: records read.
  `unresolved` and `invalid_identifier` should be about 0.
- `syfo_narmesteleder_pdl_aktor_ident_set_total{result}`: `unknown`, `stale`,
  `unchanged` and `applied` sets. While the group reads new records, `stale`
  should be at most the batch size (500) times the number of restarts. In a
  rebuild most records are older than the persons' offsets, so `stale` is high.
- `syfo_narmesteleder_pdl_aktor_person_change_total{change}`: `merged` and
  `split` count sets that merged or split persons; `created` and `deleted`
  count persons. In a first read, splits come only from recent records and
  should be few.

Before and after a full read, run these and post the counts in the issue:

```sql
SELECT count(*) FROM person;

-- Persons with more than one ident
SELECT count(*) FROM (SELECT person_id FROM person_identification GROUP BY person_id HAVING count(*) > 1) t;

-- Persons without idents: a race between registration and the merge, removed by #673
SELECT count(*) FROM person p WHERE NOT EXISTS (SELECT 1 FROM person_identification i WHERE i.person_id = p.id);
```

Run these every hour during a full read, and again after it. If one is not 0,
turn the consumer off and investigate before it writes more.

```sql
-- Persons with idents but no current ident
SELECT count(*) FROM (SELECT person_id FROM person_identification GROUP BY person_id HAVING NOT bool_or(is_current)) t;
```

Only while no offsets have ever been cleared (after a reset, a set that is
unchanged leaves its person's offset `NULL`):

```sql
-- Persons with more than one ident that the merge never wrote
SELECT count(*) FROM (
    SELECT i.person_id FROM person_identification i JOIN person p ON p.id = i.person_id
    WHERE p.ident_event_offset IS NULL GROUP BY i.person_id HAVING count(*) > 1
) t;
```

## The consumer stopped for good

The log has `kafka_consumer_crashed` from `ConsumerRunner` with consumer
`pdl-aktor`, and lag grows.

- `PdlAktorPartitionsException`: either a record came from a partition other
  than 0, or the broker reported a partition count other than 1 or no
  metadata for the topic. Check the topic's partition count in PDL's topic
  definition or with PDL. If it has more than one partition, do not turn the
  consumer on again: offsets are only ordered within a partition, so the merge
  must be redesigned first. If it has one, find out which of the causes it was
  before you restart the consumer.
- Authentication, authorization or configuration: fix the access or
  configuration and deploy.

## Rebuild

A rebuild reads the topic again from the start.

1. Turn the consumer off, deploy, and wait until no pod with the consumer on
   is left (steps 1–2 under [Reset offsets](#reset-offsets)). An old pod can
   still finish a merge while it terminates.
2. Change `person.aktorConsumer.groupId`, turn the consumer on and deploy.
   `autoOffsetReset = earliest` starts the new group from the beginning.

Keep every `ident_event_offset`: it makes records older than a person's last
change stale.

A person with offset `NULL` is not protected. When the read passes an old
record that PDL has since split, it can merge two persons. Lookups across
idents then show the other person's relations until the consumer applies
PDL's later record for them, which ends the window. In a full read that can
take hours, depending on how far apart the two records are in the log, and
longer if the consumer stops or gets stuck before the later one: follow the
lag, and fix a stop at once (see
[The consumer stopped for good](#the-consumer-stopped-for-good)). This needs a
split that compaction has not removed yet (up to 30 days). Avoid a planned
rebuild within 30 days after a split announced in `#aktør-splitt`. If the
group's committed offsets expire while the consumer is off, Kafka starts the
same kind of read by itself.

## Reset offsets

`NAVN_V1` and `PersonEnrichmentTask` write names only while a person's
`ident_event_offset` is the one they read before their PDL lookup
([Person names](../data-flow.md#person-names)). A lookup that started before
the consumer's last merge, or before the reset, could match again. Neither
writer has a switch, so the pods are restarted before and after the reset.

Set `<cluster>` to `prod-gcp` or `dev-gcp`, the cluster whose database you
reset.

1. Turn the consumer off and deploy.
2. Wait until the deploy is complete and no pod with the consumer on is left,
   not even one that is terminating:
   ```bash
   kubectl --context <cluster> -n team-esyfo rollout status deployment/esyfo-narmesteleder
   kubectl --context <cluster> -n team-esyfo get pods -l app=esyfo-narmesteleder
   ```
3. Restart every pod, and wait until no old pod is left. No lookup then holds
   a snapshot from before the last merge.
   ```bash
   kubectl --context <cluster> -n team-esyfo rollout restart deployment/esyfo-narmesteleder
   kubectl --context <cluster> -n team-esyfo rollout status deployment/esyfo-narmesteleder
   kubectl --context <cluster> -n team-esyfo get pods -l app=esyfo-narmesteleder
   ```
4. `UPDATE person SET ident_event_offset = NULL;`
5. Restart every pod again as in step 3. No lookup then holds a snapshot from
   before the reset.
6. Keep the consumer off until you rebuild.

## PDL recreates the topic

The offsets of a new topic start again from 0, so every stored offset would
make its records stale. The consumer cannot tell a new topic from the old one.

1. When PDL announces the recreation, turn the consumer off (steps 1–2 under
   [Reset offsets](#reset-offsets)) and keep it off. Ask PDL to wait until it
   is off.
2. When the new topic exists, follow [Reset offsets](#reset-offsets) from
   step 3.
3. Rebuild with a new group.

If PDL recreated the topic without notice, the consumer may have skipped new
records as stale or applied them against persons with older or `NULL`
offsets. Lag can fall to 0 either way. Follow the same steps as soon as you
learn about it.

## Known gap

A set is skipped while none of its fnrs is registered. If one of them is
registered later, that person gets only that fnr until PDL publishes the set
again. A relation on another of its fnrs then gets a second person, and
lookups miss it. A rebuild corrects it; #926 closes the gap for new relations.
