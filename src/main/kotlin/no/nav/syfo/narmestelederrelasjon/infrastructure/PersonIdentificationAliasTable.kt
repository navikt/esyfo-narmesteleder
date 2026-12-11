package no.nav.syfo.narmestelederrelasjon.infrastructure

import no.nav.syfo.ident.PersonalIdentificationNumber
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.java.javaUUID
import org.jetbrains.exposed.v1.jdbc.select

/**
 * Read-only projection of the person module's `person_identification_alias` view; use it only in `select`.
 * Each known fnr has one row per fnr of the same person, including itself.
 */
internal object PersonIdentificationAliasTable : Table("person_identification_alias") {
    val fnr = varchar("fnr", 11)
    val alias = varchar("alias", 11)
    val personId = javaUUID("person_id")
}

/** Every stored fnr of the person that [ident] belongs to; empty when [ident] is unknown. Runs in the caller's transaction. */
internal fun fnrsOfSamePersonAs(ident: PersonalIdentificationNumber): List<String> = PersonIdentificationAliasTable
    .select(PersonIdentificationAliasTable.alias)
    .where { PersonIdentificationAliasTable.fnr eq ident.value }
    .map { it[PersonIdentificationAliasTable.alias] }
