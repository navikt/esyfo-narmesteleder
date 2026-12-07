package no.nav.syfo.organisasjonstilgang.infrastructure.altinntilganger

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import no.nav.syfo.faker
import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.organisasjonstilgang.application.AccessToken
import no.nav.syfo.organisasjonstilgang.application.AccessibleOrganization
import no.nav.syfo.organisasjonstilgang.application.ListAccessibleOrganizationsResult
import no.nav.syfo.organisasjonstilgang.application.OPPGI_NARMESTELEDER_RESOURCE
import no.nav.syfo.organisasjonstilgang.application.OrganizationAccessSubject
import no.nav.syfo.platform.auth.UserPrincipal
import no.nav.syfo.platform.upstream.UpstreamError
import no.nav.syfo.platform.upstream.UpstreamFailure
import no.nav.syfo.platform.upstream.UpstreamFailureStage
import no.nav.syfo.platform.upstream.UpstreamResult

class AltinnTilgangerServiceTest :
    FunSpec({
        val altinnTilgangerClient = StubAltinnTilgangerClient()
        val altinnTilgangerService = AltinnTilgangerService(altinnTilgangerClient)

        beforeTest {
            altinnTilgangerClient.result = UpstreamResult.Success(altinnTilgangerResponse())
        }

        context("find") {
            val userPrincipal = UserPrincipal(faker.fnr(), "token")
            val subject = OrganizationAccessSubject.PersonnelManager(PersonalIdentificationNumber(userPrincipal.ident), AccessToken(userPrincipal.token))

            test("should return Success null when the organization is absent") {
                altinnTilgangerService.getAltinnTilgangForOrgnr(userPrincipal, faker.orgnummer()) shouldBe UpstreamResult.Success(null)
                altinnTilgangerService.find(subject) shouldBe ListAccessibleOrganizationsResult.Listed(emptyList())
            }

            test("should return unavailable when the upstream request fails") {
                val failure = UpstreamFailure(ALTINN_TILGANGER, UpstreamFailureStage.REQUEST, null, IllegalStateException("Synthetic failure"))
                altinnTilgangerClient.result = UpstreamResult.Failure(failure)

                altinnTilgangerService.find(subject) shouldBe ListAccessibleOrganizationsResult.Unavailable(failure)
                altinnTilgangerService.getAltinnTilgangForOrgnr(userPrincipal, faker.orgnummer()) shouldBe UpstreamResult.Failure(failure)
            }

            test("should pass the personnel manager identity and access token to the client") {
                altinnTilgangerService.find(subject) shouldBe ListAccessibleOrganizationsResult.Listed(emptyList())
                altinnTilgangerClient.principal shouldBe userPrincipal
            }

            test("should propagate the client isError failure to both callers") {
                val failure = UpstreamFailure(ALTINN_TILGANGER, UpstreamFailureStage.RESPONSE, 200, errors = listOf(UpstreamError("is_error")))
                altinnTilgangerClient.result = UpstreamResult.Failure(failure)

                altinnTilgangerService.find(subject) shouldBe ListAccessibleOrganizationsResult.Unavailable(failure)
                altinnTilgangerService.getAltinnTilgangForOrgnr(userPrincipal, faker.orgnummer()) shouldBe UpstreamResult.Failure(failure)
            }

            test("should keep parent as context when only child has narmesteleder access to document OR semantics") {
                val (parent, child) = List(2) { faker.orgnummer() }
                val childWithAccess = altinnTilgang(
                    orgnr = child,
                    altinn3Tilganger = setOf(OPPGI_NARMESTELEDER_RESOURCE),
                )
                val parentWithoutAccess = altinnTilgang(
                    orgnr = parent,
                    underenheter = listOf(childWithAccess),
                )

                altinnTilgangerClient.result = UpstreamResult.Success(altinnTilgangerResponse(parentWithoutAccess))
                altinnTilgangerService.getAltinnTilgangForOrgnr(userPrincipal, child) shouldBe UpstreamResult.Success(childWithAccess)

                altinnTilgangerService.find(subject) shouldBe ListAccessibleOrganizationsResult.Listed(
                    listOf(
                        AccessibleOrganization(
                            organizationNumber = parent,
                            name = "Org $parent",
                            subOrganizations = listOf(
                                AccessibleOrganization(
                                    organizationNumber = child,
                                    name = "Org $child",
                                    subOrganizations = emptyList(),
                                ),
                            ),
                        ),
                    ),
                )
            }

            test("should keep parent with access while filtering out child without access") {
                val parent = faker.orgnummer()
                val childWithoutAccess = altinnTilgang(orgnr = faker.orgnummer())
                val parentWithAccess = altinnTilgang(
                    orgnr = parent,
                    altinn3Tilganger = setOf(OPPGI_NARMESTELEDER_RESOURCE),
                    underenheter = listOf(childWithoutAccess),
                )

                altinnTilgangerClient.result = UpstreamResult.Success(altinnTilgangerResponse(parentWithAccess))

                altinnTilgangerService.find(subject) shouldBe ListAccessibleOrganizationsResult.Listed(
                    listOf(
                        AccessibleOrganization(
                            organizationNumber = parent,
                            name = "Org $parent",
                            subOrganizations = emptyList(),
                        ),
                    ),
                )
            }

            test("should return empty list when neither parent nor children have narmesteleder access") {
                val childWithoutAccess = altinnTilgang(orgnr = faker.orgnummer())
                val parentWithoutAccess = altinnTilgang(
                    orgnr = faker.orgnummer(),
                    underenheter = listOf(childWithoutAccess),
                )

                altinnTilgangerClient.result = UpstreamResult.Success(altinnTilgangerResponse(parentWithoutAccess))

                altinnTilgangerService.find(subject) shouldBe ListAccessibleOrganizationsResult.Listed(emptyList())
            }
        }
    })

private fun altinnTilgang(
    orgnr: String,
    altinn3Tilganger: Set<String> = emptySet(),
    underenheter: List<AltinnTilgang> = emptyList(),
    navn: String = "Org $orgnr",
) = AltinnTilgang(
    orgnr = orgnr,
    altinn3Tilganger = altinn3Tilganger,
    underenheter = underenheter,
    navn = navn,
    organisasjonsform = "BEDR",
)

private fun altinnTilgangerResponse(vararg hierarki: AltinnTilgang) = AltinnTilgangerResponse(
    isError = false,
    hierarki = hierarki.toList(),
    orgNrTilTilganger = emptyMap(),
    tilgangTilOrgNr = emptyMap(),
)

private class StubAltinnTilgangerClient : AltinnTilgangerClient {
    var result: UpstreamResult<AltinnTilgangerResponse> = UpstreamResult.Success(altinnTilgangerResponse())
    var principal: UserPrincipal? = null
    override suspend fun fetchAltinnTilganger(bruker: UserPrincipal): UpstreamResult<AltinnTilgangerResponse> {
        principal = bruker
        return result
    }
}
