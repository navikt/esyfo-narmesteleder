package no.nav.syfo.person.application

import java.time.LocalDate

/** Person details from the person register, stored in the local `person` table. */
data class RegisteredPerson(
    val firstName: String,
    val middleName: String?,
    val lastName: String,
    val birthDate: LocalDate?,
)
