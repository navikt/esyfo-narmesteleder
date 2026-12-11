package no.nav.syfo.narmestelederrelasjon.infrastructure

import org.jetbrains.exposed.v1.core.Alias
import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.ColumnSet
import org.jetbrains.exposed.v1.core.Join
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.alias
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.java.javaUUID

/** Read-only projection of the person module's `person` table for the names that relation reads return; use it only in `select`. */
internal object PersonNameTable : Table("person") {
    val id = javaUUID("id")
    val fornavn = varchar("fornavn", 255).nullable()
    val mellomnavn = varchar("mellomnavn", 255).nullable()
    val etternavn = varchar("etternavn", 255).nullable()
}

/**
 * Left-joins [person] for the person that the stored [fnr] belongs to. The fnr's own row in the alias view gives
 * exactly one person per known fnr, so the join adds no rows. An unknown fnr gives null names.
 */
internal fun ColumnSet.leftJoinPersonName(fnr: Column<String>, person: Alias<PersonNameTable>): Join {
    val ident = PersonIdentificationAliasTable.alias("${person.alias}_ident")
    return join(
        otherTable = ident,
        joinType = JoinType.LEFT,
        additionalConstraint = {
            (ident[PersonIdentificationAliasTable.fnr] eq fnr) and (ident[PersonIdentificationAliasTable.alias] eq fnr)
        },
    ).join(
        otherTable = person,
        joinType = JoinType.LEFT,
        onColumn = ident[PersonIdentificationAliasTable.personId],
        otherColumn = person[PersonNameTable.id],
    )
}
