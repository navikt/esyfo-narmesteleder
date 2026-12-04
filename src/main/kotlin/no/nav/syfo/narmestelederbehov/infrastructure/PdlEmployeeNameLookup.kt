package no.nav.syfo.narmestelederbehov.infrastructure

import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.integration.pdl.PdlClient
import no.nav.syfo.narmestelederbehov.application.EmployeeNameLookup
import no.nav.syfo.narmestelederbehov.application.EmployeeNameLookupResult
import no.nav.syfo.platform.upstream.UpstreamResult

class PdlEmployeeNameLookup(private val client: PdlClient) : EmployeeNameLookup {
    override suspend fun find(employeeIdent: PersonalIdentificationNumber): EmployeeNameLookupResult = when (val result = client.getPerson(employeeIdent.value)) {
        is UpstreamResult.Failure -> EmployeeNameLookupResult.Unavailable(result.failure)
        is UpstreamResult.Success -> when (val name = result.value?.toBehovPersonName()) {
            null -> EmployeeNameLookupResult.NotFound
            is UpstreamResult.Failure -> EmployeeNameLookupResult.Unavailable(name.failure)
            is UpstreamResult.Success -> name.value?.let { EmployeeNameLookupResult.Found(it) } ?: EmployeeNameLookupResult.NotFound
        }
    }
}
