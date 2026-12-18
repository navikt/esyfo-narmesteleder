package no.nav.syfo.organisasjonstilgang.infrastructure

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import no.nav.syfo.faker
import no.nav.syfo.ident.OrganizationNumber
import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.organisasjonstilgang.application.AccessToken
import no.nav.syfo.organisasjonstilgang.application.DenialReason
import no.nav.syfo.organisasjonstilgang.application.FakeOrganizationAccess
import no.nav.syfo.organisasjonstilgang.application.McpActingAs
import no.nav.syfo.organisasjonstilgang.application.OrganizationAccessResult
import no.nav.syfo.organisasjonstilgang.application.OrganizationAccessSubject

class McpDevOrganizationAccessTest :
    FunSpec({
        val organization = OrganizationNumber(faker.orgnummer())

        McpActingAs.entries.forEach { actingAs ->
            test("grants MCP acting as $actingAs without calling the delegate") {
                val denial = OrganizationAccessResult.Denied(DenialReason.MISSING_ORGANIZATION_ACCESS)
                val delegate = FakeOrganizationAccess(organization, denial)
                val access = McpDevOrganizationAccess(delegate)
                val subject = OrganizationAccessSubject.McpDevTool(actingAs)

                access.evaluate(subject, organization) shouldBe OrganizationAccessResult.Granted(organizationName = null)
                delegate.calls shouldBe emptyList()
            }
        }

        listOf(
            OrganizationAccessSubject.LpsSystemUser("system-user", organization),
            OrganizationAccessSubject.PersonnelManager(
                PersonalIdentificationNumber(faker.fnr()),
                AccessToken("test-token"),
            ),
        ).forEach { subject ->
            test("delegates ${subject::class.simpleName} unchanged") {
                val denial = OrganizationAccessResult.Denied(DenialReason.MISSING_RESOURCE_ACCESS)
                val delegate = FakeOrganizationAccess(organization, denial)
                val access = McpDevOrganizationAccess(delegate)

                access.evaluate(subject, organization) shouldBe denial
                delegate.calls shouldBe listOf(subject to organization)
            }
        }
    })
