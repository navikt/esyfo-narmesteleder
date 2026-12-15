package no.nav.syfo.sykmelding.infrastructure

import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.java.javaUUID
import org.jetbrains.exposed.v1.javatime.CurrentTimestampWithTimeZone
import org.jetbrains.exposed.v1.javatime.date
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

/**
 * Sent sykmeldinger from sykmeldingsregister, one row per sykmelding.
 * `fnr` is stored as received, without a foreign key, so merging or splitting persons never touches this table.
 * The index on `(fnr, orgnummer, max_tom)` serves the active-sykmelding lookup through `person_identification_alias`.
 */
internal object SykmeldingTable : Table("sykmelding") {
    val sykmeldingId = javaUUID("sykmelding_id")
    val fnr = varchar("fnr", 11)
    val orgnummer = varchar("orgnummer", 9)
    val sentAt = timestampWithTimeZone("sent_at")
    val maxTom = date("max_tom")
    val sourcePartition = integer("source_partition")
    val sourceOffset = long("source_offset")
    val created = timestampWithTimeZone("created").defaultExpression(CurrentTimestampWithTimeZone)
    val updated = timestampWithTimeZone("updated").defaultExpression(CurrentTimestampWithTimeZone)

    override val primaryKey = PrimaryKey(sykmeldingId, name = "sykmelding_pkey")

    init {
        index("sykmelding_fnr_orgnummer_max_tom_idx", false, fnr, orgnummer, maxTom)
    }
}
