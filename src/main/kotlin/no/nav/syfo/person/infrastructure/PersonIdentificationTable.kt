package no.nav.syfo.person.infrastructure

import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.javatime.CurrentTimestampWithTimeZone
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

/** Maps each fnr to the person it belongs to. A person can have several fnr; exactly one of them is current. */
internal object PersonIdentificationTable : Table("person_identification") {
    val fnr = varchar("fnr", 11)
    val personId = reference("person_id", PersonTable.id, fkName = "person_identification_person_fkey")
    val isCurrent = bool("is_current").default(true)
    val created = timestampWithTimeZone("created").defaultExpression(CurrentTimestampWithTimeZone)
    val updated = timestampWithTimeZone("updated").defaultExpression(CurrentTimestampWithTimeZone)

    override val primaryKey = PrimaryKey(fnr, name = "person_identification_pkey")
}
