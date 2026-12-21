# Data flow

How data enters the service, moves between capabilities and leaves through
HTTP or Kafka. Modules and dependency rules: [architecture](architecture.md).
Domain terms: [`CONTEXT.md`](../CONTEXT.md).

## Overview

Solid arrows are synchronous calls; dashed arrows are Kafka or background
processing.

```mermaid
flowchart LR
    callers[API consumers]
    sendtTopic[teamsykmelding.syfo-sendt-sykmelding]
    sourceLeesah[teamsykmelding.syfo-narmesteleder-leesah]
    pdlLeesah[pdl.leesah-v1]
    pdlAktor[pdl.aktor-v2]

    subgraph app[esyfo-narmesteleder]
        access[organisasjonstilgang]
        behov[narmestelederbehov]
        relation[narmestelederrelasjon]
        person[person]
        sykmelding[sykmelding]
        statistics[narmestelederstatistikk]
        tasks[Background tasks]
        db[(PostgreSQL)]
        cache[(Valkey)]
    end

    external[PDL / Aareg / Ereg / Dinesykmeldte]
    altinn[Altinn Tilganger / PDP]
    dialogporten[Dialogporten]
    commandTopic[teamsykmelding.syfo-narmesteleder]
    esyfoLeesah[team-esyfo.syfo-narmesteleder-leesah]

    callers --> access
    callers --> behov
    callers --> relation
    callers --> statistics

    sendtTopic -.-> sykmelding
    sourceLeesah -.-> behov
    sourceLeesah -.-> relation
    pdlLeesah -.-> person
    pdlAktor -.-> person
    tasks -.-> behov
    tasks -.-> relation
    tasks -.-> person
    tasks -.-> sykmelding

    behov --> access
    behov --> relation
    sykmelding --> behov
    sykmelding --> relation
    relation --> access
    relation --> person
    statistics --> access

    access --> altinn
    access --> external
    behov --> external
    relation --> external
    person --> external
    behov --> dialogporten

    behov --> db
    relation --> db
    person --> db
    sykmelding --> db
    statistics --> db
    access --> cache
    relation --> cache

    relation --> commandTopic
    relation -.-> esyfoLeesah
```

One PostgreSQL database; table ownership follows capability boundaries.
`narmestelederstatistikk`, relation search and behov expiry read other
capabilities' tables (`nl_behov`, `narmeste_leder`, `sendt_sykmelding`) only
through private read-only projections. `person` is the only writer of the
`person` and `person_identification` tables; relation reads use private read-only projections of `person`. Valkey caches Ereg organizations and PDL
person details.

## Entry points

### HTTP

| Route | Use case | Flow |
| --- | --- | --- |
| `GET /api/v1/access/organizations` | `ListAccessibleOrganizationsUseCase` | Organizations the personnel manager can access, from Altinn Tilganger. |
| `GET /api/v1/linemanager/requirement` | `ListNarmestelederbehovUseCase` | Check access, read open needs, resolve and persist missing employee names (PDL). |
| `GET /api/v1/linemanager/requirement/{id}` | `GetNarmestelederbehovUseCase` | Read need, resolve and persist missing name (PDL), **then** check access. |
| `PUT /api/v1/linemanager/requirement/{id}` | `FulfillNarmestelederbehovUseCase` | See [Fulfil a need](#fulfil-a-need). |
| `POST /api/v1/linemanager` | `SubmitNarmestelederrelasjonUseCase` | See [Submit a relation](#submit-a-relation). |
| `POST /api/v1/linemanager/revoke` | `RevokeActiveNarmestelederrelasjonUseCase` | Check access, resolve employee (PDL), validate last name, read active relations on every fnr of the person, publish once per stored employee fnr. No active relation is success. |
| `POST /internal/api/v1/lookup` | `LookupActiveNarmestelederUseCase` | Active relation for employee and organization. Entra ID role `linemanager-lookup`. |
| `POST /internal/api/v1/linemanager/search` | `SearchActiveNarmestelederrelasjonerUseCase` | Check access, search active relations. |
| `GET /internal/api/v1/employee/linemanager` | `ListActiveNarmesteledereForEmployeeUseCase` | Active relations for the authenticated employee; no organization access check. |
| `GET /internal/api/v1/linemanager/{id}` | `GetNarmestelederrelasjonUseCase` | Read relation, check access, require active sykmelding (else 404), add Ereg name. |
| `DELETE /internal/api/v1/linemanager/{id}` | `RevokeNarmestelederrelasjonUseCase` | Read relation, publish revocation. Employee or manager in the relation skip the access check, also when logged in with another fnr of the same person. |
| `GET /internal/api/v1/linemanager/statistics` | `GetNarmestelederstatistikkUseCase` | Check access, aggregate over behov, relation and sykmelding projections. |

Health, metrics and Swagger belong to `platform`.

### Kafka consumers

| Topic | Consumer | Processing |
| --- | --- | --- |
| sendt sykmelding | `SendtSykmeldingKafkaConsumer` | No `riktigNarmesteLeder` answer: create a need. Answer `NEI`: publish revocation. |
| sendt sykmelding | `PersistSendtSykmeldingConsumer` | Normalize, deduplicate and store records for search, statistics, expiry and retention. |
| source Leesah | `LeesahNLKafkaConsumer` | Behov lifecycle, see [Leesah](#ingest-and-republish-leesah). |
| source Leesah | `PersistNarmestelederRegisterFromLeesahConsumer` | Store the local relation register and republish. |
| `pdl.leesah-v1` | `PdlLeesahConsumer` | `person`: refresh names in the `person` table on `NAVN_V1`. Updates existing persons only. |
| `pdl.aktor-v2` | `PdlAktorConsumer` | `person`: off unless `person.aktorConsumer.enabled`. Merges and splits persons, see [Ident sets](#ident-sets-from-pdlaktor-v2). Never commits past a record it cannot deserialize: it retries with backoff, also on a Schema Registry 401 or 403. It stops for good on an authentication, authorization or configuration error outside record deserialization, for example from the broker or when it builds the consumer, and when the topic has more than one partition. An exception from `close()` is logged, and the consumer restarts unless it is stopping. |

All except the first, the third and `pdl.aktor-v2` are leader-controlled. `pdl.aktor-v2` has one partition, so Kafka assigns it to one pod.

### Background work

| Runs on | Entry point | Processing |
| --- | --- | --- |
| Leader | `ExpireNarmestelederbehovTask` | `ExpireNarmestelederbehovUseCase` expires needs after the sykmelding-based cutoff. |
| Leader | `PersonEnrichmentTask` | `person`: `EnrichPendingRelationPersonsUseCase` fills missing names from PDL. |
| Leader | `DeleteOldSykmeldingerTask` | `DeleteOldSykmeldinger` applies sykmelding retention. |
| Every pod, claim/lease | `employment-check-seed` loop | `SeedNarmestelederrelasjonEmploymentChecksUseCase` creates work for active relations. |
| Every pod, claim/lease | `employment-check` loop | `CheckNarmestelederrelasjonEmploymentUseCase`, see [Revoke](#revoke-a-relation). |
| Every pod, claim/lease | `dialog-dispatch` loop | `DispatchNarmestelederbehovDialogUseCase` creates, completes or expires dialogs from the latest behov state. |

Claims and leases:
[ADR-0003](adr/ADR-0003-planlagt-bakgrunnsarbeid-bruker-claim-med-lease.md).

## Write flows

### Sendt sykmelding creates a need

1. `SendtSykmeldingHandler` skips if `HasActiveNarmestelederrelasjon` finds an
   active relation.
2. `CreateNarmestelederbehov` stops if an open need exists. If no
   sykmeldingsperiode covers today, it verifies an active sykmelding in
   Dinesykmeldte.
3. Insert the need. The main organization is the sykmelding's
   `juridiskOrgnummer`, not Aareg. A partial unique index stops concurrent
   duplicates. Without a main organization the need gets an error status and no
   dialog.
4. Schedule dialog work in the same transaction. The `dialog-dispatch` loop
   resolves person details, creates the Dialogporten dialog and stores its
   state. The behov id is the `idempotentKey`, so a retry reuses a dialog that
   was created but not stored.

### Fulfil a need

1. Normalize contact details, read the need, check organization access.
2. Establish the relation: validate active sykmelding, employment and persons
   (Dinesykmeldte, Aareg, PDL), then publish to
   `teamsykmelding.syfo-narmesteleder`.
3. Mark the need fulfilled and schedule dialog work in the same transaction.
   The response does not wait for Dialogporten; the `dialog-dispatch` loop
   completes the dialog and retries failures.

Publishing comes before marking fulfilled; a failure stops later steps.

### Submit a relation

Normalize contact details, check access, then the same establishment as
fulfilment. Neither flow writes the register; the relation is stored when it
arrives on Leesah, so all validation happens before publishing. Name-validation
metrics are recorded right after matching, before any side effect can fail.

### Revoke a relation

All triggers publish `NlAvbrutt` to `teamsykmelding.syfo-narmesteleder`; the
register becomes inactive later through Leesah.

- **API:** checks access and submitted or stored relation data (see HTTP table
  for the `DELETE` exception). `POST /api/v1/linemanager/revoke` publishes one
  message per stored employee fnr. If a later publish fails, the earlier
  messages stay published and the caller gets an error. A retry can publish them
  again for fnrs that then have an active relation, so a relation established
  on such an fnr in between can also be deactivated.
- **Sendt sykmelding `NEI`:** trusts the event, publishes with
  `ARBEIDSTAGER_SYKMELDING_REVOKE`, then stores the processed brudd. A failure
  between publish and store can publish twice.
- **Employment check:** replaces team sykmelding's `narmesteleder-arbeidsforhold`.
  Keeps the relation while an employment at its organization number has not
  ended or ended at most four months ago; otherwise publishes with source
  `narmesteleder-arbeidsforhold`. Never revokes after a failed Aareg lookup.
  `NlAvbrutt` deactivates all active relations for orgnr and fnr, so a relation
  established between lookup and publish can be revoked; the reference app has
  the same race.

### Ingest and republish Leesah

`PersistNarmestelederRegisterFromLeesahConsumer`, per batch:

1. `PersistNarmestelederrelasjonerFromLeesahUseCase` rejects invalid records
   and registers missing persons (as `PENDING`) through `person`'s
   `PersonRegistration`, then upserts relations, in the same `READ_COMMITTED` transaction.
   An fnr that is an ident in `person_identification` is known; an unknown fnr
   gets a person with the fnr as its current ident. Foreign keys from
   `narmeste_leder.sykmeldt_fnr` and `narmeste_leder.narmeste_leder_fnr` to
   `person_identification` reject a relation whose fnr is not registered.
   Migration C2 (V42) validates them for existing rows.
2. Republish valid records to `team-esyfo.syfo-narmesteleder-leesah`, then
   commit offsets. A failed publish retries the batch, so downstream must
   tolerate duplicates. Tombstones are forwarded, not stored.

Contract and status mapping: [syfo-narmesteleder-leesah](kafka/syfo-narmesteleder-leesah.md).

`LeesahNLKafkaConsumer`:

- an active relation fulfils the employee's open needs and schedules their
  dialog work in the same transaction;
- deactivation by employee, manager, personnel manager or LPS requests a new
  need; employment-ended and new-manager deactivations do not. It is skipped
  when a need is open or there is no active sykmelding.

### Ident sets from `pdl.aktor-v2`

`PdlAktorRecordHandler`, per poll batch of up to 500 records:

1. Reject the batch if a record comes from a partition other than 0. After
   every rebalance each pod also asks the broker how many partitions the topic
   has. Both stop the consumer for good before it merges a batch with such a
   record or anything after such a rebalance: the merge orders events by
   offset, which works only on one partition. Kafka starts that rebalance when
   it notices new partitions, within the metadata refresh interval (5 minutes
   by default); until then the pod with partition 0 keeps merging its records
   in order, and no pod reads the new partitions.
2. Parse each record. Tombstones, persons without a folkeregisterident and
   sets without exactly one current or with a malformed folkeregisterident are
   skipped.
3. `MergePersonIdentifierSetsUseCase` applies the identifier sets in one
   `READ_COMMITTED` transaction (`ExposedPersonMerge`): it locks the owners of
   the batch's known fnrs once, skips unknown, stale and unchanged sets, then
   merges into the oldest person, gives each fnr outside the set its own new
   person, and deletes persons left without idents. Relations, behov and
   sykmeldinger never change.
4. Count the outcomes, then commit offsets. A failed batch commits nothing and
   counts nothing; a batch redelivered after a failed commit is counted again.

Offsets on `person.ident_event_offset` guard against older sets, so a
redelivered batch does not apply its changes again. A set skipped as unknown is not stored: if
one of its fnrs is registered later, the person gets only that fnr until PDL
publishes the set again. Lookups then miss relations on its other fnrs, but
never show another person's relations. Establishment with the full ident set
closes this gap (#926). Rebuilds and topic recreation:
[pdl.aktor-v2 operations](operations/pdl-aktor-v2.md).

### Person names

`PENDING` persons get names from PDL either on `pdl.leesah-v1` `NAVN_V1`
events (`UpdateRelationPersonNamesUseCase`) or through `PersonEnrichmentTask`.
Both find persons by their idents in `person_identification`.

Before the PDL lookup, both read a snapshot for each fnr: the owning
`person.id` and its `ident_event_offset`, the identity revision. The lookup
runs outside any transaction. Each write is one conditional `UPDATE` that
applies only while the fnr still belongs to that person and the revision is
unchanged; `NULL` matches only `NULL`. The `pdl.aktor-v2` merge locks every
person whose idents it changes and sets its revision. A write that waited for
that lock fails with a serialization error at `REPEATABLE READ`, and Exposed
retries it with a fresh snapshot, where it no longer matches. A result that
does not match is discarded: the person keeps the status and details the merge
left, and `syfo_narmesteleder_person_details_discarded_total{flow}` counts it.

- Enrichment counts only saved results as progress. A discarded person that is
  still `PENDING` is looked up again with a fresh snapshot in a later batch or
  pass.
- `NAVN_V1` saves the other persons, then retries the batch without committing
  offsets (`kafka_consumer_failed`, `PERSON_IDENTITY_CHANGED`), like an
  incomplete PDL response, which saves nothing. The consumer unsubscribes and
  resubscribes, resumes from the committed offset, takes fresh snapshots and
  looks the persons up again. When the partition has no valid committed
  offset, either none or one out of range, `auto.offset.reset=latest` skips
  the uncommitted batch when the consumer rejoins. In
  `syfo_narmesteleder_pdl_leesah_person_update_total`, every result except
  `pdl_error` counts only committed batches.
- The guard sees only identity changes already applied from `pdl.aktor-v2`,
  not changes in PDL that have not arrived yet. Before `ident_event_offset` is
  reset, for example after the topic is recreated, turn the `pdl.aktor-v2`
  consumer off and restart every pod before and after the reset, so no lookup
  holds a snapshot from before the last merge or the reset; otherwise such a
  snapshot can match again.

## Read flows

- Employer-facing reads check `organisasjonstilgang` first.
- Employee-facing reads use the authenticated identity, no organization access.
- Internal lookup uses an Entra ID client-credentials token with the
  `linemanager-lookup` role, granted by Nais only to configured inbound apps.
- Relation reads by employee fnr (lookup, the employee's own relations,
  revocation) match every fnr of the same person in `person_identification`. An
  fnr without an entry there matches only itself. Revocation also recognizes
  the employee or manager on any fnr of the same person.
- The behov GET endpoints write: they persist missing employee names in
  `nl_behov`. The single-behov endpoint does this before its access check.

## Consistency

- Edges (HTTP, Kafka, tasks) decide how typed upstream failures are exposed or
  retried: [ADR-0004](adr/ADR-0004-feil-fra-eksterne-systemer-er-resultater-ikke-exceptions.md).
- Transactions never include Kafka or HTTP calls.
- Establishment and revocation publish first; the register follows through
  Leesah.
- Dialogporten lags behind behov state. Every behov writer schedules dialog
  work in its own transaction, and the `dialog-dispatch` loop reconciles it.

## Planned: source Leesah decommissioning

When `teamsykmelding.syfo-narmesteleder-leesah` goes silent, both source Leesah
consumers are removed, and establishment and revocation publish directly to
`team-esyfo.syfo-narmesteleder-leesah` (produce-only today). Open decision on
how the register is updated:

- **A: consume our own topic.** Keeps publish-first ordering and one event
  stream, but the register lags events that are already public.
- **B: write the register synchronously, then publish.** Lookups are
  consistent, but a failed publish after the write loses the event unless an
  outbox or retry is added; this breaks the publish-first ordering in
  [ADR-0002](adr/ADR-0002-organiser-backend-som-en-kapabilitetsbasert-modulaer-monolitt.md).

Until then the source Leesah consumers are the only writers of the register.
