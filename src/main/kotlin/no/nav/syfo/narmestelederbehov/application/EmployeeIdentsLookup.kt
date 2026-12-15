package no.nav.syfo.narmestelederbehov.application

import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.platform.observability.applicationEvent
import no.nav.syfo.platform.observability.applicationLogger
import no.nav.syfo.platform.observability.logEvent
import no.nav.syfo.platform.upstream.UpstreamFailure
import org.slf4j.event.Level

/**
 * The fnrs of the employee's person, so a behov stored on any of them is found.
 * [current] is the person's current folkeregisterident. [all] also holds the historical ones and the fnr that was looked up.
 */
data class EmployeeIdents(val current: PersonalIdentificationNumber, val all: Set<PersonalIdentificationNumber>) {
    companion object {
        fun only(ident: PersonalIdentificationNumber) = EmployeeIdents(current = ident, all = setOf(ident))
    }
}

fun interface EmployeeIdentsLookup {
    suspend fun find(employeeIdent: PersonalIdentificationNumber): EmployeeIdentsLookupResult
}

sealed interface EmployeeIdentsLookupResult {
    data class Found(val idents: EmployeeIdents) : EmployeeIdentsLookupResult

    /** Also when the register has no single current folkeregisterident for the person. */
    data class Unavailable(val failure: UpstreamFailure) : EmployeeIdentsLookupResult
}

/** Where the person's fnrs were needed, for the fallback log. */
internal enum class EmployeeIdentsFlow {
    CREATE,
    LEESAH_FULFILLMENT,
}

/**
 * The person's fnrs, or only [employeeIdent] when they cannot be found. Matching across fnrs improves behov handling
 * when PDL answers, but never blocks it. A fallback is logged without idents, and [onFallback] counts it.
 */
internal suspend fun EmployeeIdentsLookup.findOrOnly(
    employeeIdent: PersonalIdentificationNumber,
    flow: EmployeeIdentsFlow,
    onFallback: (UpstreamFailure) -> Unit,
): EmployeeIdents = when (val found = find(employeeIdent)) {
    is EmployeeIdentsLookupResult.Found -> found.idents
    is EmployeeIdentsLookupResult.Unavailable -> {
        fallbackLogger.logEvent(employeeIdentsFallback, flow, upstreamFailure = found.failure)
        onFallback(found.failure)
        EmployeeIdents.only(employeeIdent)
    }
}

private val fallbackLogger = applicationLogger(EmployeeIdentsLookup::class.java)

private val employeeIdentsFallback = applicationEvent<EmployeeIdentsFlow>(
    name = "narmestelederbehov_employee_idents_fallback",
    level = Level.WARN,
    message = "PDL could not give the employee's fnrs; matching only the fnr in the event",
    upstream = "pdl",
    fields = mapOf("flow" to { it.name }),
)
