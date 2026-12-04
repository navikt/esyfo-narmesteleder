package no.nav.syfo.narmestelederbehov.infrastructure

import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.integration.pdl.PdlClient
import no.nav.syfo.integration.pdl.PdlPerson
import no.nav.syfo.narmestelederbehov.application.EmployeePerson
import no.nav.syfo.narmestelederbehov.application.EmployeePersonLookup
import no.nav.syfo.narmestelederbehov.application.EmployeePersonLookupResult
import no.nav.syfo.platform.upstream.UpstreamResult

class PdlEmployeePersonLookup(private val client: PdlClient) : EmployeePersonLookup {
    override suspend fun find(employeeIdent: PersonalIdentificationNumber): EmployeePersonLookupResult = when (val result = client.getPerson(employeeIdent.value)) {
        is UpstreamResult.Failure -> EmployeePersonLookupResult.Unavailable(result.failure)
        is UpstreamResult.Success -> when (val person = result.value?.toEmployeePerson()) {
            null -> EmployeePersonLookupResult.NotFound
            is UpstreamResult.Failure -> EmployeePersonLookupResult.Unavailable(person.failure)
            is UpstreamResult.Success -> person.value?.let { EmployeePersonLookupResult.Found(it) } ?: EmployeePersonLookupResult.NotFound
        }
    }
}

private fun PdlPerson.toEmployeePerson(): UpstreamResult<EmployeePerson?> = when (val name = toBehovPersonName()) {
    is UpstreamResult.Failure -> name
    is UpstreamResult.Success -> UpstreamResult.Success(
        name.value?.let { EmployeePerson(name = it, birthDate = person.foedselsdato?.firstOrNull()?.foedselsdato) },
    )
}
