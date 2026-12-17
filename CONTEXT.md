# Narmesteleder

This glossary defines the canonical domain terms used by
`esyfo-narmesteleder`. Technical roles and actions are named in English, while
established domain terms remain Norwegian.

## Language

**Narmestelederbehov**:
A temporary need for an employer to report who is the narmesteleder for an
employee. It can be created, fulfilled, expired or end in a documented error
state.
_Avoid_: Requirement when the specific domain concept is meant.

**Narmestelederrelasjon**:
The connection between an employee, a narmesteleder and an organization. It has
an identity and an active period and can be established or revoked.
_Avoid_: Narmestelederbehov, generic Relation. Legal documents call it a
"NL-kobling".

**Sykmelding**:
The sickness certificate whose state and periods may trigger a
narmestelederbehov or a revocation of a narmestelederrelasjon.
_Avoid_: Sick leave when the concrete sykmelding record or event is meant.

**Organisasjonstilgang**:
The business decision that a caller may act for a specific organization. It is
separate from authentication, which only establishes the caller's identity.
_Avoid_: Authentication, generic permission.

**PersonalIdentificationNumber**:
The official eleven-digit identifier for a person, either a fødselsnummer or a
D-nummer, used across module boundaries. It is distinct from an internal
database row identifier.
_Avoid_: PersonIdent; PersonId when it is unclear whether the value is an
official identifier or a database ID; personnummer, which is only the last five
digits of a fødselsnummer.

**Identsett**:
All the PersonalIdentificationNumbers that PDL currently assigns to one person,
both the gjeldende ident and historical ones.
_Avoid_: Identgraf, alias, ident history; aktør-ID as a key for a person.

**Gjeldende ident**:
The ident in an identsett that PDL marks as the person's current one. The
other idents in the set are historical.
_Avoid_: New ident, active ident.

**Identendring**:
A change PDL makes to a person's identsett: a new gjeldende ident, a merge of
two persons or a split of one person.
_Avoid_: Re-keying, which moves stored data to a new ident; the relation status
`IDENTENDRING`, which means that team sykmelding ended a relation.

**PersonalIdentificationNumberSet**:
All folkeregisteridenter of one person: exactly one current and any number of
historical ones. Owned by `person`.
_Avoid_: Identer, when it is unclear whether PDL's raw list or the resolved set is meant.

**NPID**:
Navs personidentifikator, which PDL gives persons who have no folkeregisterident.
Everyone in a narmestelederrelasjon has a fødselsnummer or D-nummer, and PDL
makes an NPID historical when the person gets one, so `person` does not store
NPIDs; PDL keeps their history if a need arises.
_Avoid_: BOST-nummer (its former name); PersonalIdentificationNumber.

**OrganizationNumber**:
The official nine-digit identifier for an organization.
_Avoid_: OrganizationId when the value is specifically an organization number.
