package no.nav.syfo.narmestelederbehov.infrastructure

import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.integration.pdl.PdlClient
import no.nav.syfo.narmestelederbehov.application.EmployeePerson
import no.nav.syfo.narmestelederbehov.application.EmployeePersonLookup
import no.nav.syfo.narmestelederbehov.application.EmployeePersonLookupResult
import no.nav.syfo.platform.upstream.getOrElse

class PdlEmployeePersonLookup(private val client: PdlClient) : EmployeePersonLookup {
    override suspend fun find(employeeIdent: PersonalIdentificationNumber): EmployeePersonLookupResult {
        val pdlPerson = client.getPerson(employeeIdent.value).getOrElse { return EmployeePersonLookupResult.Unavailable(it) }
            ?: return EmployeePersonLookupResult.NotFound
        val name = pdlPerson.toBehovPersonName().getOrElse { return EmployeePersonLookupResult.Unavailable(it) }
            ?: return EmployeePersonLookupResult.NotFound
        val birthDate = pdlPerson.person.foedselsdato?.firstOrNull()?.foedselsdato
        return EmployeePersonLookupResult.Found(EmployeePerson(name = name, birthDate = birthDate))
    }
}
