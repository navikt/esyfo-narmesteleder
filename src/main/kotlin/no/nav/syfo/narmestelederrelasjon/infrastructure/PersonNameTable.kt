package no.nav.syfo.narmestelederrelasjon.infrastructure

import org.jetbrains.exposed.v1.core.Table

/** Read-only projection of the person module's `person` table for the names that relation reads return; use it only in `select`. */
internal object PersonNameTable : Table("person") {
    val fnr = varchar("fnr", 11)
    val fornavn = varchar("fornavn", 255).nullable()
    val mellomnavn = varchar("mellomnavn", 255).nullable()
    val etternavn = varchar("etternavn", 255).nullable()
}
