package no.nav.syfo.narmestelederrelasjon.infrastructure

import org.apache.kafka.common.utils.Utils
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.java.javaUUID
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import org.jetbrains.exposed.v1.jdbc.insert

internal object LeesahCheckpoint : Table("leesah_mirror_checkpoint") {
    val partition = integer("source_partition")
    val lastOffset = long("last_offset")
    override val primaryKey = PrimaryKey(partition)
}

internal enum class DeliveryState { READY, CLAIMED, SENT, FAILED }

internal object LeesahOutbox : Table("leesah_outbox") {
    const val PARTITIONS = 3
    val id = long("id").autoIncrement()
    val key = text("record_key")
    val payload = binary("payload").nullable()
    val partition = integer("target_partition")
    val state = enumerationByName<DeliveryState>("state", 16).databaseGenerated()
    val attempt = integer("attempt").databaseGenerated()
    val nextAttempt = timestampWithTimeZone("next_attempt_time").databaseGenerated()
    val token = javaUUID("claim_token").nullable()
    val createdAt = timestampWithTimeZone("created_at").databaseGenerated()
    val sentAt = timestampWithTimeZone("sent_at").nullable()
    val lastFailure = varchar("last_failure", 32).nullable()
    override val primaryKey = PrimaryKey(id)

    /** The caller serializes writes for this key before appending, in the register transaction. */
    fun append(recordKey: String, value: String?) {
        insert {
            it[key] = recordKey
            it[payload] = value?.encodeToByteArray()
            // Kafka's default keyed partitioner with StringSerializer.
            it[partition] = Utils.toPositive(Utils.murmur2(recordKey.encodeToByteArray())) % PARTITIONS
        }
    }
}
