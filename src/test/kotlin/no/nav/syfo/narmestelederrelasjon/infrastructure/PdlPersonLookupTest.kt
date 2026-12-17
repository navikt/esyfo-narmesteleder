package no.nav.syfo.narmestelederrelasjon.infrastructure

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
import no.nav.syfo.narmestelederrelasjon.application.PersonDetails
import no.nav.syfo.narmestelederrelasjon.application.PersonLookupResult
import no.nav.syfo.narmestelederrelasjon.domain.PersonNameDetails
import no.nav.syfo.narmestelederrelasjon.domain.RegisteredName
import no.nav.syfo.platform.upstream.UpstreamError
import no.nav.syfo.platform.upstream.UpstreamFailure
import no.nav.syfo.platform.upstream.UpstreamFailureStage
import no.nav.syfo.platform.upstream.UpstreamResult

class PdlPersonLookupTest :
    FunSpec({
        val ident = PersonalIdentificationNumber(faker.fnr())
        val person = PdlPerson(
            PersonResponse(listOf(Navn("Test", "Middle", "Name"), Navn("Test", null, "Previous")), foedselsdato = emptyList()),
            listOf(Ident(ident.value, historisk = false, Ident.GRUPPE_IDENT_FNR)),
        )

        fun lookup(result: UpstreamResult<PdlPerson?>) = PdlPersonLookup(StubPdlClient(result))

        test("maps the resolved ident and registered names") {
            lookup(UpstreamResult.Success(person)).find(ident) shouldBe PersonLookupResult.Found(
                PersonDetails(
                    ident,
                    PersonNameDetails(
                        firstName = "Test",
                        lastName = "Name",
                        middleName = "Middle",
                        registeredNames = listOf(RegisteredName("Name", "Middle"), RegisteredName("Previous", null)),
                    ),
                ),
            )
        }

        listOf(
            "no person" to null,
            "a missing name" to person.copy(person = person.person.copy(navn = emptyList())),
            "a missing name with unresolved idents" to person.copy(
                person = person.person.copy(navn = emptyList()),
                identer = listOf(Ident(ident.value, historisk = true, Ident.GRUPPE_IDENT_FNR)),
            ),
            "a missing folkeregisterident" to person.copy(identer = emptyList()),
            "only other identifier groups" to person.copy(
                identer = listOf(
                    Ident("actor", historisk = false, "AKTORID"),
                    Ident("npid", historisk = false, "NPID"),
                ),
            ),
        ).forEach { (case, response) ->
            test("$case gives NotFound") {
                lookup(UpstreamResult.Success(response)).find(ident) shouldBe PersonLookupResult.NotFound
            }
        }

        test("selects the current ident when historical idents come first") {
            val historical = Ident(faker.dnummer(), historisk = true, Ident.GRUPPE_IDENT_FNR)
            val older = Ident(faker.fnr(), historisk = true, Ident.GRUPPE_IDENT_FNR)
            val response = person.copy(identer = listOf(historical, older) + person.identer)

            val result = lookup(UpstreamResult.Success(response)).find(PersonalIdentificationNumber(historical.ident))

            result.shouldBeInstanceOf<PersonLookupResult.Found>().person.personIdent shouldBe ident
        }

        mapOf(
            "no_current" to listOf(Ident(faker.dnummer(), historisk = true, Ident.GRUPPE_IDENT_FNR)),
            "several_current" to (person.identer + Ident(faker.fnr(), historisk = false, Ident.GRUPPE_IDENT_FNR)),
        ).forEach { (detail, identer) ->
            test("$detail gives Unavailable without idents in the error") {
                val result = lookup(UpstreamResult.Success(person.copy(identer = identer))).find(ident)
                val failure = result.shouldBeInstanceOf<PersonLookupResult.Unavailable>().failure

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

            lookup(UpstreamResult.Failure(failure)).find(ident) shouldBe PersonLookupResult.Unavailable(failure)
        }
    })
