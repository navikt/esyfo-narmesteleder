package no.nav.syfo.narmestelederbehov.infrastructure

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import no.nav.syfo.faker
import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.integration.pdl.Ident
import no.nav.syfo.integration.pdl.Navn
import no.nav.syfo.integration.pdl.PdlPerson
import no.nav.syfo.integration.pdl.PersonResponse
import no.nav.syfo.integration.pdl.StubPdlClient
import no.nav.syfo.narmestelederbehov.application.BehovPersonName
import no.nav.syfo.narmestelederbehov.application.EmployeeNameLookupResult
import no.nav.syfo.platform.upstream.UpstreamError
import no.nav.syfo.platform.upstream.UpstreamFailure
import no.nav.syfo.platform.upstream.UpstreamFailureStage
import no.nav.syfo.platform.upstream.UpstreamName
import no.nav.syfo.platform.upstream.UpstreamResult

class PdlEmployeeNameLookupTest :
    FunSpec({
        val ident = PersonalIdentificationNumber(faker.fnr())
        val person = PdlPerson(
            PersonResponse(listOf(Navn("Test", "Middle", "Employee"), Navn("Previous", null, "Name"))),
            listOf(Ident(ident.value, false, Ident.GRUPPE_IDENT_FNR)),
        )

        test("maps the first name and performs a fresh lookup on every call") {
            val historical = Ident(faker.dnummer(), true, Ident.GRUPPE_IDENT_FNR)
            val client = StubPdlClient(UpstreamResult.Success(person.copy(identer = listOf(historical) + person.identer)))
            val lookup = PdlEmployeeNameLookup(client)
            repeat(2) { lookup.find(ident) shouldBe EmployeeNameLookupResult.Found(BehovPersonName("Test", "Middle", "Employee")) }
            client.requests shouldBe listOf(ident.value, ident.value)
        }

        listOf(
            "no person" to null,
            "a missing name" to person.copy(person = PersonResponse(emptyList())),
            "a missing folkeregisterident" to person.copy(identer = listOf(Ident("actor", false, "AKTORID"))),
        ).forEach { (case, response) ->
            test("$case gives NotFound") {
                PdlEmployeeNameLookup(StubPdlClient(UpstreamResult.Success(response))).find(ident) shouldBe EmployeeNameLookupResult.NotFound
            }
        }

        test("preserves validation of a malformed folkeregisterident") {
            shouldThrow<IllegalArgumentException> {
                PdlEmployeeNameLookup(StubPdlClient(UpstreamResult.Success(person.copy(identer = listOf(Ident("invalid", false, Ident.GRUPPE_IDENT_FNR)))))).find(ident)
            }.message shouldBe "PersonalIdentificationNumber must be exactly 11 digits"
        }

        mapOf(
            "no_current" to listOf(Ident(ident.value, true, Ident.GRUPPE_IDENT_FNR)),
            "several_current" to (person.identer + Ident(faker.fnr(), false, Ident.GRUPPE_IDENT_FNR)),
        ).forEach { (detail, identer) ->
            test("$detail gives Unavailable without idents in the error") {
                val failure = PdlEmployeeNameLookup(StubPdlClient(UpstreamResult.Success(person.copy(identer = identer))))
                    .find(ident).shouldBeInstanceOf<EmployeeNameLookupResult.Unavailable>().failure

                failure shouldBe UpstreamFailure(
                    UpstreamName("pdl"),
                    UpstreamFailureStage.RESPONSE,
                    200,
                    errors = listOf(UpstreamError("unresolved_folkeregisterident", detail = detail)),
                )
            }
        }

        test("a missing name gives NotFound before the identer are considered") {
            val noName = person.copy(person = PersonResponse(emptyList()), identer = listOf(Ident(ident.value, true, Ident.GRUPPE_IDENT_FNR)))

            PdlEmployeeNameLookup(StubPdlClient(UpstreamResult.Success(noName))).find(ident) shouldBe EmployeeNameLookupResult.NotFound
        }

        test("propagates failure as Unavailable without interpreting the protocol") {
            val failure = UpstreamFailure(UpstreamName("pdl"), UpstreamFailureStage.RESPONSE, 200, errors = listOf(UpstreamError("server_error")))
            PdlEmployeeNameLookup(StubPdlClient(UpstreamResult.Failure(failure))).find(ident) shouldBe EmployeeNameLookupResult.Unavailable(failure)
        }
    })
