package no.nav.syfo.narmestelederrelasjon.infrastructure

import no.nav.syfo.ident.PersonalIdentificationNumber
import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inSubQuery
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

/** True when this stored fnr belongs to the same person as [ident]; false when [ident] is unknown. */
internal fun Column<String>.belongsToSamePersonAs(ident: PersonalIdentificationNumber): Op<Boolean> = this inSubQuery PersonIdentificationAliasTable
    .select(PersonIdentificationAliasTable.alias)
    .where { PersonIdentificationAliasTable.fnr eq ident.value }
