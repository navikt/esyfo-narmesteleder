package no.nav.syfo.person.infrastructure.kafka

/**
 * Thrown by [PdlLeesahConsumer] to retry a batch without committing its offsets when the identity of some persons
 * changed during the PDL lookup. The other persons in the batch are already updated.
 */
internal class PersonIdentityChangedException : RuntimeException("Person identity changed during the PDL lookup") {
    companion object {
        const val ERROR_CODE = "PERSON_IDENTITY_CHANGED"
    }
}
