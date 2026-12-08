package no.nav.syfo.narmestelederrelasjon.application.revoke

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import no.nav.syfo.faker
import no.nav.syfo.ident.OrganizationNumber
import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.narmestelederrelasjon.application.PublishNarmestelederrelasjonRevocationCommand
import no.nav.syfo.narmestelederrelasjon.application.RecordingRevocationPublisher

class RevokeNarmestelederrelasjonFromSendtSykmeldingUseCaseTest :
    FunSpec({
        test("publishes the revocation with the employee as sendt sykmelding initiator") {
            val published = mutableListOf<PublishNarmestelederrelasjonRevocationCommand>()
            val useCase = RevokeNarmestelederrelasjonFromSendtSykmeldingUseCase(RecordingRevocationPublisher { published += it })
            val employee = PersonalIdentificationNumber(faker.fnr())
            val organization = OrganizationNumber(faker.orgnummer())

            useCase.execute(RevokeNarmestelederrelasjonFromSendtSykmeldingCommand(employee, organization))

            published shouldBe listOf(
                PublishNarmestelederrelasjonRevocationCommand(
                    employeeIdent = employee,
                    organizationNumber = organization,
                    initiator = RevocationInitiator.EMPLOYEE_SENDT_SYKMELDING,
                ),
            )
        }
    })
