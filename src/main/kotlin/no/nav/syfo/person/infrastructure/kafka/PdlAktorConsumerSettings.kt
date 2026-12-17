package no.nav.syfo.person.infrastructure.kafka

data class PdlAktorConsumerSettings(
    val enabled: Boolean,
    val groupId: String,
    val autoOffsetReset: String,
)
