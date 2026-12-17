package no.nav.syfo.narmestelederbehov.infrastructure

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import no.nav.syfo.faker
import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.integration.pdl.Foedselsdato
import no.nav.syfo.integration.pdl.Ident
import no.nav.syfo.integration.pdl.Navn
import no.nav.syfo.integration.pdl.PDL
import no.nav.syfo.integration.pdl.PdlPerson
import no.nav.syfo.integration.pdl.PersonResponse
import no.nav.syfo.integration.pdl.StubPdlClient
import no.nav.syfo.narmestelederbehov.application.BehovPersonName
import no.nav.syfo.narmestelederbehov.application.EmployeePerson
import no.nav.syfo.narmestelederbehov.application.EmployeePersonLookupResult
import no.nav.syfo.platform.upstream.UpstreamError
import no.nav.syfo.platform.upstream.UpstreamFailure
import no.nav.syfo.platform.upstream.UpstreamFailureStage
import no.nav.syfo.platform.upstream.UpstreamResult
import java.time.LocalDate

class PdlEmployeePersonLookupTest :
    FunSpec({
        val employeeIdent = PersonalIdentificationNumber(faker.fnr())
        val names = listOf(Navn("Test", "Middle", "Employee"), Navn("Previous", null, "Name"))
        val person = PdlPerson(PersonResponse(names, foedselsdato = emptyList()), listOf(Ident(employeeIdent.value, historisk = false, Ident.GRUPPE_IDENT_FNR)))

        fun lookup(result: UpstreamResult<PdlPerson?>) = PdlEmployeePersonLookup(StubPdlClient(result))

        test("maps the first name and the first birth date") {
            val birthDates = listOf(Foedselsdato(LocalDate.of(1990, 1, 2)), Foedselsdato(LocalDate.of(1980, 3, 4)))
            val historical = Ident(faker.dnummer(), historisk = true, Ident.GRUPPE_IDENT_FNR)
            val response = person.copy(
                person = PersonResponse(names, birthDates),
                identer = listOf(historical) + person.identer,
            )

            val result = lookup(UpstreamResult.Success(response)).find(employeeIdent)

            result shouldBe EmployeePersonLookupResult.Found(
                EmployeePerson(BehovPersonName("Test", "Middle", "Employee"), LocalDate.of(1990, 1, 2)),
            )
        }

        test("returns no birth date when PDL has none") {
            lookup(UpstreamResult.Success(person)).find(employeeIdent) shouldBe
                EmployeePersonLookupResult.Found(EmployeePerson(BehovPersonName("Test", "Middle", "Employee"), null))
        }

        listOf(
            "no person" to null,
            "a missing name" to person.copy(person = person.person.copy(navn = emptyList())),
            "a missing name with unresolved idents" to person.copy(
                person = person.person.copy(navn = emptyList()),
                identer = listOf(Ident(employeeIdent.value, historisk = true, Ident.GRUPPE_IDENT_FNR)),
            ),
            "a missing folkeregisterident" to person.copy(identer = listOf(Ident("actor", historisk = false, "AKTORID"))),
        ).forEach { (case, response) ->
            test("$case gives NotFound") {
                lookup(UpstreamResult.Success(response)).find(employeeIdent) shouldBe EmployeePersonLookupResult.NotFound
            }
        }

        test("rejects a malformed folkeregisterident like the name lookup") {
            val response = person.copy(identer = listOf(Ident("invalid", historisk = false, Ident.GRUPPE_IDENT_FNR)))

            shouldThrow<IllegalArgumentException> {
                lookup(UpstreamResult.Success(response)).find(employeeIdent)
            }.message shouldBe "PersonalIdentificationNumber must be exactly 11 digits"
        }

        mapOf(
            "no_current" to listOf(Ident(employeeIdent.value, historisk = true, Ident.GRUPPE_IDENT_FNR)),
            "several_current" to (person.identer + Ident(faker.fnr(), historisk = false, Ident.GRUPPE_IDENT_FNR)),
        ).forEach { (detail, identer) ->
            test("$detail gives Unavailable without idents in the error") {
                val result = lookup(UpstreamResult.Success(person.copy(identer = identer))).find(employeeIdent)
                val failure = result.shouldBeInstanceOf<EmployeePersonLookupResult.Unavailable>().failure

                failure shouldBe UpstreamFailure(
                    PDL,
                    UpstreamFailureStage.RESPONSE,
                    200,
                    errors = listOf(UpstreamError("unresolved_folkeregisterident", detail = detail)),
                )
            }
        }

        test("propagates failure as Unavailable") {
            val failure = UpstreamFailure(PDL, UpstreamFailureStage.RESPONSE, 200, errors = listOf(UpstreamError("server_error")))

            lookup(UpstreamResult.Failure(failure)).find(employeeIdent) shouldBe EmployeePersonLookupResult.Unavailable(failure)
        }
    })
