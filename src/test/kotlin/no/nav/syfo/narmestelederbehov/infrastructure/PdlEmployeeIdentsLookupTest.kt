package no.nav.syfo.narmestelederbehov.infrastructure

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import no.nav.syfo.faker
import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.integration.pdl.Ident
import no.nav.syfo.integration.pdl.Navn
import no.nav.syfo.integration.pdl.PDL
import no.nav.syfo.integration.pdl.PdlPerson
import no.nav.syfo.integration.pdl.PersonResponse
import no.nav.syfo.integration.pdl.StubPdlClient
import no.nav.syfo.narmestelederbehov.application.EmployeeIdents
import no.nav.syfo.narmestelederbehov.application.EmployeeIdentsLookupResult
import no.nav.syfo.platform.upstream.UpstreamError
import no.nav.syfo.platform.upstream.UpstreamFailure
import no.nav.syfo.platform.upstream.UpstreamFailureStage
import no.nav.syfo.platform.upstream.UpstreamResult

class PdlEmployeeIdentsLookupTest :
    FunSpec({
        val (eventIdent, current, historical) = faker.distinctFnrs(3).map(::PersonalIdentificationNumber)
        fun fnr(ident: PersonalIdentificationNumber, historisk: Boolean) = Ident(ident.value, historisk, Ident.GRUPPE_IDENT_FNR)
        fun person(vararg identer: Ident) = PdlPerson(PersonResponse(listOf(Navn("Test", null, "Employee")), emptyList()), identer.toList())
        fun lookup(result: UpstreamResult<PdlPerson?>) = PdlEmployeeIdentsLookup(StubPdlClient(result))

        test("finds the current and historical fnrs, plus the fnr in the event, in any order") {
            val response = person(
                fnr(historical, historisk = true),
                Ident("1234567890123", historisk = false, "AKTORID"),
                fnr(current, historisk = false),
            )

            lookup(UpstreamResult.Success(response)).find(eventIdent) shouldBe EmployeeIdentsLookupResult.Found(
                EmployeeIdents(current = current, all = setOf(current, historical, eventIdent)),
            )
        }

        mapOf(
            "no person" to (null to "none"),
            "no folkeregisterident" to (person(Ident("1234567890123", historisk = false, "AKTORID")) to "none"),
            "no current folkeregisterident" to (person(fnr(eventIdent, historisk = true)) to "no_current"),
            "several current folkeregisteridenter" to (person(fnr(eventIdent, historisk = false), fnr(current, historisk = false)) to "several_current"),
        ).forEach { (case, responseAndDetail) ->
            val (response, detail) = responseAndDetail
            test("$case gives Unavailable without idents in the error, so the caller retries") {
                lookup(UpstreamResult.Success(response)).find(eventIdent) shouldBe EmployeeIdentsLookupResult.Unavailable(
                    UpstreamFailure(
                        PDL,
                        UpstreamFailureStage.RESPONSE,
                        200,
                        errors = listOf(UpstreamError("unresolved_folkeregisterident", detail = detail)),
                    ),
                )
            }
        }

        test("propagates a PDL failure as Unavailable") {
            val failure = UpstreamFailure(PDL, UpstreamFailureStage.RESPONSE, 200, errors = listOf(UpstreamError("server_error")))

            lookup(UpstreamResult.Failure(failure)).find(eventIdent) shouldBe EmployeeIdentsLookupResult.Unavailable(failure)
        }
    })
