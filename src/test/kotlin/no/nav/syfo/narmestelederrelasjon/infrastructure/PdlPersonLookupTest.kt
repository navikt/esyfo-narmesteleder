package no.nav.syfo.narmestelederrelasjon.infrastructure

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
import no.nav.syfo.narmestelederrelasjon.application.PersonDetails
import no.nav.syfo.narmestelederrelasjon.application.PersonLookupResult
import no.nav.syfo.narmestelederrelasjon.domain.PersonNameDetails
import no.nav.syfo.narmestelederrelasjon.domain.RegisteredName
import no.nav.syfo.platform.upstream.UpstreamError
import no.nav.syfo.platform.upstream.UpstreamFailure
import no.nav.syfo.platform.upstream.UpstreamFailureStage
import no.nav.syfo.platform.upstream.UpstreamName
import no.nav.syfo.platform.upstream.UpstreamResult

class PdlPersonLookupTest :
    FunSpec({
        val ident = PersonalIdentificationNumber(faker.fnr())
        val person = PdlPerson(
            PersonResponse(listOf(Navn("Test", "Middle", "Name"), Navn("Test", null, "Previous"))),
            listOf(Ident(ident.value, false, Ident.GRUPPE_IDENT_FNR)),
        )

        test("maps the resolved ident and registered names") {
            PdlPersonLookup(StubPdlClient(UpstreamResult.Success(person))).find(ident) shouldBe PersonLookupResult.Found(
                PersonDetails(ident, PersonNameDetails("Test", "Name", "Middle", listOf(RegisteredName("Name", "Middle"), RegisteredName("Previous", null)))),
            )
        }

        listOf(
            "no person" to null,
            "a missing name" to person.copy(person = PersonResponse(emptyList())),
            "a missing name with unresolved idents" to person.copy(
                person = PersonResponse(emptyList()),
                identer = listOf(Ident(ident.value, true, Ident.GRUPPE_IDENT_FNR)),
            ),
            "a missing folkeregisterident" to person.copy(identer = emptyList()),
            "only other identifier groups" to person.copy(identer = listOf(Ident("actor", false, "AKTORID"), Ident("npid", false, "NPID"))),
        ).forEach { (case, response) ->
            test("$case gives NotFound") {
                PdlPersonLookup(StubPdlClient(UpstreamResult.Success(response))).find(ident) shouldBe PersonLookupResult.NotFound
            }
        }

        test("selects the current ident when historical idents come first") {
            val historical = Ident(faker.dnummer(), true, Ident.GRUPPE_IDENT_FNR)
            val older = Ident(faker.fnr(), true, Ident.GRUPPE_IDENT_FNR)

            PdlPersonLookup(StubPdlClient(UpstreamResult.Success(person.copy(identer = listOf(historical, older) + person.identer))))
                .find(PersonalIdentificationNumber(historical.ident)).shouldBeInstanceOf<PersonLookupResult.Found>().person.personIdent shouldBe ident
        }

        mapOf(
            "no current folkeregisterident" to ("no_current" to listOf(Ident(faker.dnummer(), true, Ident.GRUPPE_IDENT_FNR))),
            "several current folkeregisteridenter" to ("several_current" to (person.identer + Ident(faker.fnr(), false, Ident.GRUPPE_IDENT_FNR))),
        ).forEach { (case, expected) ->
            test("$case gives Unavailable without idents in the error") {
                val failure = PdlPersonLookup(StubPdlClient(UpstreamResult.Success(person.copy(identer = expected.second))))
                    .find(ident).shouldBeInstanceOf<PersonLookupResult.Unavailable>().failure

                failure shouldBe UpstreamFailure(
                    UpstreamName("pdl"),
                    UpstreamFailureStage.RESPONSE,
                    200,
                    errors = listOf(UpstreamError("unresolved_folkeregisterident", detail = expected.first)),
                )
            }
        }

        test("propagates failure as Unavailable without interpreting the protocol") {
            val failure = UpstreamFailure(UpstreamName("pdl"), UpstreamFailureStage.RESPONSE, 200, errors = listOf(UpstreamError("server_error")))
            PdlPersonLookup(StubPdlClient(UpstreamResult.Failure(failure))).find(ident) shouldBe PersonLookupResult.Unavailable(failure)
        }
    })
