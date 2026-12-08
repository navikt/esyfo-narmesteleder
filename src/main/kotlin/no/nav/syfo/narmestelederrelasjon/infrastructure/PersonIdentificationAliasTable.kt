package no.nav.syfo.narmestelederrelasjon.infrastructure

import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.java.javaUUID

/**
 * Read-only projection of the person module's `person_identification_alias` view; use it only in `select`.
 * Each known fnr has one row per fnr of the same person, including itself.
 */
internal object PersonIdentificationAliasTable : Table("person_identification_alias") {
    val fnr = varchar("fnr", 11)
    val alias = varchar("alias", 11)
    val personId = javaUUID("person_id")
}

