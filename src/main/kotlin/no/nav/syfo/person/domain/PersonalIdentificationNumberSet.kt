package no.nav.syfo.person.domain

import no.nav.syfo.ident.PersonalIdentificationNumber

/** A folkeregisterident as the register reports it, before it is validated. */
data class RegisteredIdentifier(val value: String, val historical: Boolean)

/** All folkeregisteridenter of one person: exactly one [current] and any number of [historical]. */
@ConsistentCopyVisibility
data class PersonalIdentificationNumberSet private constructor(
    val current: PersonalIdentificationNumber,
    val historical: Set<PersonalIdentificationNumber>,
) {
    companion object {
        /**
         * Independent of the order of [identifiers].
         *
         * @throws IllegalArgumentException when an identifier is malformed.
         */
        fun resolve(identifiers: List<RegisteredIdentifier>): Resolution {
            if (identifiers.isEmpty()) return Resolution.NoIdentifiers

            val (historicalEntries, currentEntries) = identifiers.partition { it.historical }
            val current = currentEntries.map { PersonalIdentificationNumber(it.value) }.toSet()
            val historical = historicalEntries.map { PersonalIdentificationNumber(it.value) }.toSet()

            return when (current.size) {
                0 -> Resolution.Unresolved(UnresolvedReason.NO_CURRENT)
                1 -> {
                    val currentIdent = current.single()
                    val historicalOnly = historical - currentIdent
                    Resolution.Resolved(PersonalIdentificationNumberSet(currentIdent, historicalOnly))
                }
                else -> Resolution.Unresolved(UnresolvedReason.SEVERAL_CURRENT)
            }
        }
    }

    sealed interface Resolution {
        data class Resolved(val set: PersonalIdentificationNumberSet) : Resolution

        /** The person has no folkeregisterident, for example only an NPID or an aktør-ID. */
        data object NoIdentifiers : Resolution

        /** The person has folkeregisteridenter, but the register does not say which one is current. */
        data class Unresolved(val reason: UnresolvedReason) : Resolution
    }

    enum class UnresolvedReason {
        NO_CURRENT,
        SEVERAL_CURRENT,
    }
}
