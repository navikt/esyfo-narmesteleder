package no.nav.syfo.narmestelederbehov.infrastructure

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import no.nav.syfo.faker
import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.integration.pdl.Ident
import no.nav.syfo.integration.pdl.Navn
import no.nav.syfo.integration.pdl.PDL
import no.nav.syfo.integration.pdl.PdlPerson
import no.nav.syfo.integration.pdl.PersonResponse
import no.nav.syfo.integration.pdl.StubPdlClient
import no.nav.syfo.narmestelederbehov.application.BehovPersonName
import no.nav.syfo.narmestelederbehov.application.EmployeeNameLookupResult
import no.nav.syfo.platform.upstream.UpstreamError
import no.nav.syfo.platform.upstream.UpstreamFailure
import no.nav.syfo.platform.upstream.UpstreamFailureStage
import no.nav.syfo.platform.upstream.UpstreamResult

class PdlEmployeeNameLookupTest :
    FunSpec({
        val ident = PersonalIdentificationNumber(faker.fnr())
        val person = PdlPerson(
            PersonResponse(listOf(Navn("Test", "Middle", "Employee"), Navn("Previous", null, "Name")), foedselsdato = emptyList()),
            listOf(Ident(ident.value, historisk = false, Ident.GRUPPE_IDENT_FNR)),
        )

        fun lookup(result: UpstreamResult<PdlPerson?>) = PdlEmployeeNameLookup(StubPdlClient(result))

        test("maps the first name and performs a fresh lookup on every call") {
            val historical = Ident(faker.dnummer(), historisk = true, Ident.GRUPPE_IDENT_FNR)
            val response = person.copy(identer = listOf(historical) + person.identer)
            val client = StubPdlClient(UpstreamResult.Success(response))
            val lookup = PdlEmployeeNameLookup(client)

            repeat(2) {
                lookup.find(ident) shouldBe EmployeeNameLookupResult.Found(BehovPersonName("Test", "Middle", "Employee"))
            }
            client.requests shouldBe listOf(ident.value, ident.value)
        }

        listOf(
            "no person" to null,
            "a missing name" to person.copy(person = person.person.copy(navn = emptyList())),
            "a missing name with unresolved idents" to person.copy(
                person = person.person.copy(navn = emptyList()),
                identer = listOf(Ident(ident.value, historisk = true, Ident.GRUPPE_IDENT_FNR)),
            ),
            "a missing folkeregisterident" to person.copy(identer = listOf(Ident("actor", historisk = false, "AKTORID"))),
        ).forEach { (case, response) ->
            test("$case gives NotFound") {
                lookup(UpstreamResult.Success(response)).find(ident) shouldBe EmployeeNameLookupResult.NotFound
            }
        }

        test("preserves validation of a malformed folkeregisterident") {
            val response = person.copy(identer = listOf(Ident("invalid", historisk = false, Ident.GRUPPE_IDENT_FNR)))

            shouldThrow<IllegalArgumentException> {
                lookup(UpstreamResult.Success(response)).find(ident)
            }.message shouldBe "PersonalIdentificationNumber must be exactly 11 digits"
        }

        mapOf(
            "no_current" to listOf(Ident(ident.value, historisk = true, Ident.GRUPPE_IDENT_FNR)),
            "several_current" to (person.identer + Ident(faker.fnr(), historisk = false, Ident.GRUPPE_IDENT_FNR)),
        ).forEach { (detail, identer) ->
            test("$detail gives Unavailable without idents in the error") {
                val result = lookup(UpstreamResult.Success(person.copy(identer = identer))).find(ident)
                val failure = result.shouldBeInstanceOf<EmployeeNameLookupResult.Unavailable>().failure

                failure shouldBe UpstreamFailure(
                    PDL,
                    UpstreamFailureStage.RESPONSE,
                    200,
                    errors = listOf(UpstreamError("unresolved_folkeregisterident", detail = detail)),
                )
            }
        }

        test("propagates failure as Unavailable without interpreting the protocol") {
            val failure = UpstreamFailure(PDL, UpstreamFailureStage.RESPONSE, 200, errors = listOf(UpstreamError("server_error")))

            lookup(UpstreamResult.Failure(failure)).find(ident) shouldBe EmployeeNameLookupResult.Unavailable(failure)
        }
    })
