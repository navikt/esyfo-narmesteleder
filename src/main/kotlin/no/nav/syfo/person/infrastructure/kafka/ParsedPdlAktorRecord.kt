package no.nav.syfo.person.infrastructure.kafka

import no.nav.person.pdl.aktor.v2.Aktor
import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.person.domain.PersonalIdentificationNumberSet
import no.nav.syfo.person.domain.PersonalIdentificationNumberSet.Resolution
import no.nav.syfo.person.domain.PersonalIdentificationNumberSet.UnresolvedReason
import no.nav.syfo.person.domain.RegisteredIdentifier
import org.apache.kafka.clients.consumer.ConsumerRecord
import java.time.Instant
import no.nav.person.pdl.aktor.v2.Type as IdentType

/** What one `pdl.aktor-v2` record says about a person's folkeregisteridenter. Only [IdentifierSet] carries idents. */
sealed interface ParsedPdlAktorRecord {
    /** The person's folkeregisteridenter, and the Kafka timestamp of the record they came from. */
    data class IdentifierSet(
        val identifiers: PersonalIdentificationNumberSet,
        val timestamp: Instant,
    ) : ParsedPdlAktorRecord

    /** PDL has deleted the key, for example a historical aktør-ID after a merge. */
    data object Tombstone : ParsedPdlAktorRecord

    /** The person has only an aktør-ID, an NPID or ident types this schema copy does not know. */
    data object NoFolkeregisterident : ParsedPdlAktorRecord

    /** The person has folkeregisteridenter, but PDL does not say which one is current. */
    data class Unresolved(val reason: UnresolvedReason) : ParsedPdlAktorRecord

    /** A folkeregisterident is not 11 digits. */
    data object InvalidIdentifier : ParsedPdlAktorRecord
}

/** Reads the folkeregisteridenter in a `pdl.aktor-v2` record and ignores aktør-ID, NPID and unknown ident types. */
fun parsePdlAktorRecord(record: ConsumerRecord<String, Aktor?>): ParsedPdlAktorRecord {
    val aktor = record.value() ?: return ParsedPdlAktorRecord.Tombstone
    val identifiers = aktor.identifikatorer
        .filter { it.type == IdentType.FOLKEREGISTERIDENT }
        .map { RegisteredIdentifier(it.idnummer, historical = !it.gjeldende) }
    if (identifiers.any { !PersonalIdentificationNumber.isValid(it.value) }) return ParsedPdlAktorRecord.InvalidIdentifier

    return when (val resolution = PersonalIdentificationNumberSet.resolve(identifiers)) {
        is Resolution.Resolved -> ParsedPdlAktorRecord.IdentifierSet(resolution.set, Instant.ofEpochMilli(record.timestamp()))
        Resolution.NoIdentifiers -> ParsedPdlAktorRecord.NoFolkeregisterident
        is Resolution.Unresolved -> ParsedPdlAktorRecord.Unresolved(resolution.reason)
    }
}
