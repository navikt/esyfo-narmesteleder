package no.nav.syfo.narmestelederbehov.infrastructure

import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.integration.pdl.PdlClient
import no.nav.syfo.narmestelederbehov.application.EmployeeNameLookup
import no.nav.syfo.narmestelederbehov.application.EmployeeNameLookupResult
import no.nav.syfo.platform.upstream.getOrElse

class PdlEmployeeNameLookup(private val client: PdlClient) : EmployeeNameLookup {
    override suspend fun find(employeeIdent: PersonalIdentificationNumber): EmployeeNameLookupResult {
        val pdlPerson = client.getPerson(employeeIdent.value).getOrElse { return EmployeeNameLookupResult.Unavailable(it) }
            ?: return EmployeeNameLookupResult.NotFound
        val name = pdlPerson.toBehovPersonName().getOrElse { return EmployeeNameLookupResult.Unavailable(it) }
            ?: return EmployeeNameLookupResult.NotFound
        return EmployeeNameLookupResult.Found(name)
    }
}
