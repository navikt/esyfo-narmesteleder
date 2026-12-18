package no.nav.syfo.narmestelederrelasjon.application.submit

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.matchers.types.shouldBeSameInstanceAs
import no.nav.syfo.faker
import no.nav.syfo.ident.OrganizationNumber
import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.narmestelederrelasjon.application.establish.EstablishNarmestelederrelasjonCommand
import no.nav.syfo.narmestelederrelasjon.application.establish.EstablishNarmestelederrelasjonResult
import no.nav.syfo.narmestelederrelasjon.domain.ManagerContactInput
import no.nav.syfo.narmestelederrelasjon.domain.RelationSource
import no.nav.syfo.organisasjonstilgang.application.AccessToken
import no.nav.syfo.organisasjonstilgang.application.DenialReason
import no.nav.syfo.organisasjonstilgang.application.FakeOrganizationAccess
import no.nav.syfo.organisasjonstilgang.application.McpActingAs
import no.nav.syfo.organisasjonstilgang.application.OrganizationAccessResult
import no.nav.syfo.organisasjonstilgang.application.OrganizationAccessSubject
import no.nav.syfo.platform.upstream.UpstreamFailure
import no.nav.syfo.platform.upstream.UpstreamFailureStage
import no.nav.syfo.platform.upstream.UpstreamName

private val employeeIdent = PersonalIdentificationNumber(faker.fnr())
private val organizationNumber = OrganizationNumber(faker.orgnummer())
private val manager = ManagerContactInput(PersonalIdentificationNumber(faker.fnr()), "Manager", " manager@example.test ", "+47 90 00 00 00")
private val systemUser = OrganizationAccessSubject.LpsSystemUser("system-id", OrganizationNumber(faker.orgnummer()))
private val personnelManager = OrganizationAccessSubject.PersonnelManager(PersonalIdentificationNumber(faker.fnr()), AccessToken("test-token"))

class SubmitNarmestelederrelasjonUseCaseTest :
    FunSpec({
        test("unavailable access stops before establishment") {
            val effects = mutableListOf<String>()
            val failure = UpstreamFailure(UpstreamName("arbeidsgiver-altinn-tilganger"), UpstreamFailureStage.RESPONSE, 503, IllegalStateException())
            val result = recordingUseCase(effects, OrganizationAccessResult.Unavailable(failure)).execute(command(personnelManager))
            result shouldBe SubmitNarmestelederrelasjonResult.UpstreamUnavailable(failure)
            result.shouldBeInstanceOf<SubmitNarmestelederrelasjonResult.UpstreamUnavailable>().failure shouldBeSameInstanceAs failure
            effects shouldBe listOf("access")
        }

        listOf(
            systemUser to RelationSource.LPS,
            personnelManager to RelationSource.PERSONNEL_MANAGER,
            OrganizationAccessSubject.McpDevTool(McpActingAs.LPS) to RelationSource.LPS,
            OrganizationAccessSubject.McpDevTool(McpActingAs.PERSONNEL_MANAGER) to RelationSource.PERSONNEL_MANAGER,
        ).forEach { (subject, source) ->
            test("${subject::class.simpleName} normalizes before access and passes the submitted employee last name and source $source to establish") {
                val effects = mutableListOf<String>()
                var established: EstablishNarmestelederrelasjonCommand? = null
                val access = FakeOrganizationAccess(organizationNumber, effects = effects)
                val useCase = SubmitNarmestelederrelasjonUseCase(
                    access,
                    {
                        effects += "establish"
                        established = it
                        EstablishNarmestelederrelasjonResult.Published
                    },
                )
                useCase.execute(command(subject)) shouldBe SubmitNarmestelederrelasjonResult.Established(source)
                access.calls shouldBe listOf(subject to organizationNumber)
                effects shouldBe listOf("access", "establish")
                established?.manager?.mobile?.value shouldBe "+4790000000"
                established?.manager?.email?.value shouldBe "manager@example.test"
                established?.employeeLastName shouldBe "Employee"
                established?.source shouldBe source
            }
        }

        test("maps upstream unavailable to its own result without wrapping it as an establish rejection") {
            val failure = UpstreamFailure(UpstreamName("texas"), UpstreamFailureStage.TOKEN_EXCHANGE, 503, IllegalStateException())
            val useCase = SubmitNarmestelederrelasjonUseCase(
                { _, _ -> OrganizationAccessResult.Granted(organizationName = null) },
                { EstablishNarmestelederrelasjonResult.UpstreamUnavailable(failure) },
            )
            useCase.execute(command(systemUser)) shouldBe SubmitNarmestelederrelasjonResult.UpstreamUnavailable(failure)
        }

        test("invalid contact stops before access or establishment") {
            val effects = mutableListOf<String>()
            val useCase = recordingUseCase(effects)
            val result = useCase.execute(command(systemUser).copy(manager = manager.copy(mobile = "invalid")))
            result.shouldBeInstanceOf<SubmitNarmestelederrelasjonResult.InvalidManagerContactDetails>()
            effects shouldBe emptyList()
        }

        test("access denial stops before establishment") {
            val effects = mutableListOf<String>()
            val useCase = recordingUseCase(effects, OrganizationAccessResult.Denied(DenialReason.SYSTEM_USER_REJECTED))
            useCase.execute(command(systemUser)) shouldBe
                SubmitNarmestelederrelasjonResult.AccessDenied(DenialReason.SYSTEM_USER_REJECTED, organizationNumber)
            effects shouldBe listOf("access")
        }
    })

private fun command(subject: OrganizationAccessSubject) = SubmitNarmestelederrelasjonCommand(employeeIdent, "Employee", organizationNumber, manager, subject)

private fun recordingUseCase(
    effects: MutableList<String>,
    accessResult: OrganizationAccessResult = OrganizationAccessResult.Granted(organizationName = null),
) = SubmitNarmestelederrelasjonUseCase(
    { _, _ ->
        effects += "access"
        accessResult
    },
    {
        effects += "establish"
        EstablishNarmestelederrelasjonResult.Published
    },
)
