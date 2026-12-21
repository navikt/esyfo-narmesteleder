package no.nav.syfo.person.infrastructure.kafka

/**
 * `pdl.aktor-v2` has more than one partition. The merge orders ident sets by offset, which only works on one
 * partition, so the consumer stops for good before it writes anything. The procedure must be redesigned first.
 */
internal class PdlAktorPartitionsException(message: String) : IllegalStateException(message)
