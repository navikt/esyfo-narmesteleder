package no.nav.syfo.narmestelederbehov.api

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import no.nav.syfo.faker
import no.nav.syfo.ident.OrganizationNumber
import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.narmestelederbehov.application.BehovPersonName
import no.nav.syfo.narmestelederbehov.application.GetNarmestelederbehovResult
import no.nav.syfo.narmestelederbehov.application.narmestelederbehovDetails
import no.nav.syfo.narmestelederbehov.domain.BehovReason
import no.nav.syfo.organisasjonstilgang.application.DenialReason
import no.nav.syfo.organisasjonstilgang.application.OPPGI_NARMESTELEDER_RESOURCE
import no.nav.syfo.platform.api.ApiErrorException
import no.nav.syfo.platform.api.ErrorType

class GetNarmestelederbehovHttpMappingTest :
    FunSpec({
        test("maps all read response fields") {
            val behov = narmestelederbehovDetails(
                managerIdent = PersonalIdentificationNumber(faker.fnr()),
                middleName = null,
                reason = BehovReason.DEAKTIVERT_LEDER,
            )
            val dto = GetNarmestelederbehovResult.Found(
                behov = behov,
                name = BehovPersonName(firstName = "First", middleName = "Middle", lastName = "Last"),
                organizationName = "Org",
            ).toLinemanagerRequirementRead()
            dto.id shouldBe behov.id.value
            dto.employeeIdentificationNumber.value shouldBe behov.employeeIdent.value
            dto.orgNumber.value shouldBe behov.organizationNumber.value
            dto.mainOrgNumber.value shouldBe behov.mainOrganizationNumber
            dto.managerIdentificationNumber?.value shouldBe behov.managerIdent?.value
            dto.orgName shouldBe "Org"
            dto.name.firstName shouldBe "First"
            dto.name.middleName shouldBe "Middle"
            dto.name.lastName shouldBe "Last"
            dto.created shouldBe behov.created
            dto.updated shouldBe behov.updated
            dto.status shouldBe LineManagerRequirementStatus.CREATED
            dto.revokedBy shouldBe RevokedBy.LINEMANAGER
        }

        mapOf(
            BehovReason.DEAKTIVERT_LEDER to RevokedBy.LINEMANAGER,
            BehovReason.DEAKTIVERT_ARBEIDSTAKER to RevokedBy.EMPLOYEE,
            BehovReason.DEAKTIVERT_ARBEIDSTAKER_INNSENDT_SYKMELDING to RevokedBy.EMPLOYEE,
            BehovReason.NY_LEDER to null,
            BehovReason.UKJENT to null,
        ).forEach { (reason, revokedBy) ->
            test("maps behov reason $reason to revokedBy $revokedBy") {
                GetNarmestelederbehovResult.Found(
                    behov = narmestelederbehovDetails(reason = reason),
                    name = BehovPersonName(firstName = "First", middleName = null, lastName = "Last"),
                    organizationName = "Org",
                ).toLinemanagerRequirementRead().revokedBy shouldBe revokedBy
            }
        }

        test("missing id maps to the published 404 message and type") {
            val error = shouldThrow<ApiErrorException.NotFoundException> {
                GetNarmestelederbehovResult.NotFound.toLinemanagerRequirementRead()
            }
            error.errorMessage shouldBe "LinemanagerRequirement"
            error.type shouldBe ErrorType.NOT_FOUND
            error.isAlreadyLogged shouldBe true
        }

        val deniedOrganization = OrganizationNumber(faker.orgnummer())
        mapOf(
            DenialReason.MISSING_ORGANIZATION_ACCESS to Pair("User lacks access to organization: ${deniedOrganization.value}", ErrorType.MISSING_ORG_ACCESS),
            DenialReason.MISSING_RESOURCE_ACCESS to Pair(
                "User lacks access to required Altinn resource for organization: ${deniedOrganization.value}",
                ErrorType.MISSING_ALITINN_RESOURCE_ACCESS,
            ),
            DenialReason.SYSTEM_USER_REJECTED to Pair(
                "System user does not have access to $OPPGI_NARMESTELEDER_RESOURCE resource",
                ErrorType.MISSING_ALITINN_RESOURCE_ACCESS,
            ),
        ).forEach { (reason, expected) ->
            test("denial $reason maps to the same 403 error type and message as PUT") {
                val error = shouldThrow<ApiErrorException.ForbiddenException> {
                    GetNarmestelederbehovResult.AccessDenied(reason = reason, organizationNumber = deniedOrganization)
                        .toLinemanagerRequirementRead()
                }
                error.errorMessage shouldBe expected.first
                error.type shouldBe expected.second
                error.isAlreadyLogged shouldBe true
            }
        }

        test("missing person maps to 500") {
            val error = shouldThrow<ApiErrorException.InternalServerErrorException> {
                GetNarmestelederbehovResult.PersonNotFound.toLinemanagerRequirementRead()
            }
            error.errorMessage shouldBe "Something went wrong while fetching LinemanagerRequirement"
        }
    })
