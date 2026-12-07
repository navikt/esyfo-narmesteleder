package no.nav.syfo.narmestelederstatistikk.api

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import io.mockk.mockk
import no.nav.syfo.createMockToken
import no.nav.syfo.faker
import no.nav.syfo.ident.OrganizationNumber
import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.narmestelederstatistikk.application.GetNarmestelederstatistikkUseCase
import no.nav.syfo.narmestelederstatistikk.application.Narmestelederstatistikk
import no.nav.syfo.narmestelederstatistikk.observability.LINEMANAGER_STATISTICS_TOTAL
import no.nav.syfo.organisasjonstilgang.application.DenialReason
import no.nav.syfo.organisasjonstilgang.application.FakeOrganizationAccess
import no.nav.syfo.organisasjonstilgang.application.OrganizationAccessResult
import no.nav.syfo.organisasjonstilgang.application.OrganizationAccessSubject
import no.nav.syfo.platform.api.ErrorType
import no.nav.syfo.platform.api.INTERNAL_API_V1_PATH
import no.nav.syfo.platform.api.internalApiV1
import no.nav.syfo.platform.api.testApiApplication
import no.nav.syfo.platform.auth.texas.DefaultOrganization
import no.nav.syfo.platform.auth.texas.authenticateMaskinportenOrTokenX
import no.nav.syfo.platform.auth.texas.client.TexasHttpClient
import no.nav.syfo.platform.auth.texas.stubInactive
import no.nav.syfo.platform.auth.texas.stubMaskinportenSystemUser
import no.nav.syfo.platform.auth.texas.stubTokenX
import no.nav.syfo.platform.observability.METRICS_REGISTRY
import no.nav.syfo.platform.observability.assertSingleUpstreamFailureLog
import no.nav.syfo.platform.upstream.UpstreamError
import no.nav.syfo.platform.upstream.UpstreamFailure
import no.nav.syfo.platform.upstream.UpstreamFailureStage
import no.nav.syfo.platform.upstream.UpstreamName

class LinemanagerStatisticsApiTest :
    FunSpec({
        test("unavailable organization access returns 500 and logs once without reading statistics or counting") {
            val failure = UpstreamFailure(UpstreamName("arbeidsgiver-altinn-tilganger"), UpstreamFailureStage.RESPONSE, 503, errors = listOf(UpstreamError("server_error")))
            val fixture = StatisticsApiFixture(user = true, unavailable = failure)
            val before = requestCount("user")
            assertSingleUpstreamFailureLog(upstream = failure.upstream.value) {
                fixture.withApplication {
                    val response = client.get("$STATISTICS_PATH?orgNumber=$ORGANIZATION_NUMBER") { bearerAuth(fixture.token()) }
                    response.status shouldBe HttpStatusCode.InternalServerError
                    val error = mapper.readTree(response.bodyAsText())
                    error.path("type").asText() shouldBe ErrorType.UPSTREAM_SERVICE_UNAVAILABLE.name
                    error.path("message").asText() shouldBe "An upstream service is unavailable"
                }
            }
            requestCount("user") shouldBe before
        }

        listOf(false, true).forEach { user ->
            test("returns exact statistics JSON and counts successful ${if (user) "user" else "system"} requests") {
                val fixture = StatisticsApiFixture(user = user)
                val principalType = if (user) "user" else "system"
                val before = requestCount(principalType)
                fixture.withApplication {
                    val response = client.get("$STATISTICS_PATH?orgNumber=$ORGANIZATION_NUMBER") {
                        bearerAuth(fixture.token())
                    }
                    response.status shouldBe HttpStatusCode.OK
                    mapper.readTree(response.bodyAsText()) shouldBe mapper.readTree(
                        """{"employeesOnSickLeaveWithoutLinemanager":1,"employeesOnSickLeaveWithLinemanager":2,"employeesNotOnSickLeaveWithLinemanager":3}""",
                    )
                    fixture.evaluations.single().second shouldBe OrganizationNumber(ORGANIZATION_NUMBER)
                    if (user) {
                        val subject = fixture.evaluations.single().first as OrganizationAccessSubject.PersonnelManager
                        subject.personIdent shouldBe PersonalIdentificationNumber(EMPLOYEE_IDENT)
                        subject.accessToken.value() shouldBe fixture.token()
                    } else {
                        fixture.evaluations.single().first shouldBe
                            OrganizationAccessSubject.LpsSystemUser("c068399e-8d82-4dfa-937f-92d77ec0881d", OrganizationNumber(DefaultOrganization.ID.removePrefix("0192:")))
                    }
                    requestCount(principalType) shouldBe before + 1
                }
            }
        }

        listOf(
            Triple("", ErrorType.BAD_REQUEST, "Missing orgNumber parameter"),
            Triple("?orgNumber=invalid", ErrorType.INVALID_FORMAT, "OrganizationNumber must be exactly 9 digits"),
            Triple("?orgNumber=", ErrorType.INVALID_FORMAT, "OrganizationNumber must be exactly 9 digits"),
        ).forEach { (query, type, message) ->
            test("returns 400 for '$query' without checking access or counting") {
                val fixture = StatisticsApiFixture()
                val before = requestCount("system")
                fixture.withApplication {
                    val response = client.get("$STATISTICS_PATH$query") { bearerAuth(fixture.token()) }
                    response.status shouldBe HttpStatusCode.BadRequest
                    val error = mapper.readTree(response.bodyAsText())
                    error.path("type").asText() shouldBe type.name
                    error.path("message").asText() shouldBe message
                    fixture.evaluations shouldBe emptyList()
                    requestCount("system") shouldBe before
                }
            }
        }

        test("returns 403 for denied access without counting") {
            val fixture = StatisticsApiFixture(denialReason = DenialReason.MISSING_ORGANIZATION_ACCESS)
            val before = requestCount("system")
            fixture.withApplication {
                val response = client.get("$STATISTICS_PATH?orgNumber=$ORGANIZATION_NUMBER") { bearerAuth(fixture.token()) }
                response.status shouldBe HttpStatusCode.Forbidden
                val error = mapper.readTree(response.bodyAsText())
                error.path("type").asText() shouldBe ErrorType.MISSING_ORG_ACCESS.name
                error.path("message").asText() shouldBe "User lacks access to organization: $ORGANIZATION_NUMBER"
                requestCount("system") shouldBe before
            }
        }

        test("rejects an inactive token before checking access or counting") {
            val fixture = StatisticsApiFixture(activeToken = false)
            val before = requestCount("system")
            fixture.withApplication {
                client.get("$STATISTICS_PATH?orgNumber=$ORGANIZATION_NUMBER") {
                    bearerAuth(fixture.token())
                }.status shouldBe HttpStatusCode.Unauthorized
                fixture.evaluations shouldBe emptyList()
                requestCount("system") shouldBe before
            }
        }
    })

private const val ORGANIZATION_NUMBER = "910000001"
private val EMPLOYEE_IDENT = faker.fnr()
private const val TOKENX_ISSUER = "https://tokenx.nav.no"
private const val STATISTICS_PATH = "$INTERNAL_API_V1_PATH$LINEMANAGER_STATISTICS_API_PATH"
private val mapper = jacksonObjectMapper()

private class StatisticsApiFixture(
    user: Boolean = false,
    denialReason: DenialReason? = null,
    activeToken: Boolean = true,
    unavailable: UpstreamFailure? = null,
) {
    private val organizationAccess = FakeOrganizationAccess(
        OrganizationNumber(ORGANIZATION_NUMBER),
        unavailable?.let { OrganizationAccessResult.Unavailable(it) }
            ?: denialReason?.let { OrganizationAccessResult.Denied(it) }
            ?: OrganizationAccessResult.Granted(null),
    )
    val evaluations get() = organizationAccess.calls
    private val texas = mockk<TexasHttpClient>()
    private val bearerToken = createMockToken(
        if (user) EMPLOYEE_IDENT else ORGANIZATION_NUMBER,
        issuer = if (user) TOKENX_ISSUER else "https://test.maskinporten.no",
    )
    private val useCase = GetNarmestelederstatistikkUseCase(
        organizationAccess = organizationAccess,
        repository = { Narmestelederstatistikk(1, 2, 3) },
    )

    init {
        if (!activeToken) {
            texas.stubInactive()
        } else if (user) {
            texas.stubTokenX(pid = EMPLOYEE_IDENT)
        } else {
            texas.stubMaskinportenSystemUser()
        }
    }

    fun token(): String = bearerToken

    fun withApplication(block: suspend ApplicationTestBuilder.() -> Unit) {
        testApiApplication(
            texasHttpClient = texas,
            routes = { internalApiV1 { authenticateMaskinportenOrTokenX { registerLinemanagerStatisticsApi(useCase) } } },
            block = block,
        )
    }
}

private fun requestCount(principalType: String): Double = METRICS_REGISTRY
    .find(LINEMANAGER_STATISTICS_TOTAL)
    .tag("principal_type", principalType)
    .counter()
    ?.count() ?: 0.0
