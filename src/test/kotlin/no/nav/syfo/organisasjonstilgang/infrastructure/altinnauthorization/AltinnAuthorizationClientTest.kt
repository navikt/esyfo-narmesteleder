package no.nav.syfo.organisasjonstilgang.infrastructure.altinnauthorization

import io.kotest.assertions.assertSoftly
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.statement.HttpResponsePipeline
import io.ktor.http.HttpStatusCode
import io.mockk.coEvery
import io.mockk.mockk
import no.nav.syfo.faker
import no.nav.syfo.integration.respondJson
import no.nav.syfo.integration.respondWithSystemToken
import no.nav.syfo.integration.texasHttpClient
import no.nav.syfo.integration.upstreamHttpClient
import no.nav.syfo.platform.auth.texas.altinn.AltinnTokenSource
import no.nav.syfo.platform.auth.texas.altinn.TexasAltinnTokenFetcher
import no.nav.syfo.platform.auth.texas.altinn.altinnTestToken
import no.nav.syfo.platform.upstream.UpstreamFailure
import no.nav.syfo.platform.upstream.UpstreamFailureStage
import no.nav.syfo.platform.upstream.UpstreamName
import no.nav.syfo.platform.upstream.UpstreamResult
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException

class AltinnAuthorizationClientTest :
    FunSpec({
        listOf(AuthorizationDecision.Permit, AuthorizationDecision.Deny, AuthorizationDecision.NotApplicable).forEach { decision ->
            test("returns $decision from the external PDP response") {
                upstreamHttpClient(respondWithSystemToken) { request ->
                    if (request.url.encodedPath.contains("exchange")) {
                        respondJson("\"${altinnTestToken(3600)}\"")
                    } else {
                        respondJson("""{"Response":[{"Decision":"$decision"}]}""")
                    }
                }.use {
                    client(it).authorize(System("synthetic-system-user"), setOf(ORGANIZATION), "resource") shouldBe UpstreamResult.Success(decision)
                }
            }
        }

        listOf(400, 503).forEach { status ->
            test("PDP HTTP $status is a response failure with status") {
                upstreamHttpClient(respondWithSystemToken) { request ->
                    if (request.url.encodedPath.contains("exchange")) {
                        respondJson("\"${altinnTestToken(3600)}\"")
                    } else {
                        respondJson("private-provider-body", HttpStatusCode.fromValue(status))
                    }
                }.use {
                    val failure = client(it).authorize(System("synthetic-system-user"), setOf(ORGANIZATION), "resource")
                        .shouldBeInstanceOf<UpstreamResult.Failure>().failure
                    assertSoftly(failure) {
                        upstream shouldBe ALTINN_PDP
                        stage shouldBe UpstreamFailureStage.RESPONSE
                        this.status shouldBe status
                    }
                }
            }
        }

        listOf<Throwable>(IOException("Unavailable"), HttpRequestTimeoutException("https://altinn.test", 10)).forEach { cause ->
            test("PDP ${cause.javaClass.simpleName} is a request failure") {
                upstreamHttpClient(respondWithSystemToken) { request ->
                    if (request.url.encodedPath.contains("exchange")) {
                        respondJson("\"${altinnTestToken(3600)}\"")
                    } else {
                        throw cause
                    }
                }.use {
                    val failure = client(it).authorize(System("synthetic-system-user"), setOf(ORGANIZATION), "resource")
                        .shouldBeInstanceOf<UpstreamResult.Failure>().failure
                    assertSoftly(failure) {
                        upstream shouldBe ALTINN_PDP
                        stage shouldBe UpstreamFailureStage.REQUEST
                        status shouldBe null
                        this.cause?.javaClass shouldBe cause.javaClass
                    }
                }
            }
        }

        listOf(
            "malformed" to "not-json",
            "empty" to """{"Response":[]}""",
            "missing decision" to """{"Response":[{}]}""",
            "multiple including later error" to """{"Response":[{"Decision":"Permit"},{"Decision":"Indeterminate"}]}""",
            "multiple permits" to """{"Response":[{"Decision":"Permit"},{"Decision":"Permit"}]}""",
        ).forEach { (name, body) ->
            test("PDP $name fails closed with response status") {
                upstreamHttpClient(respondWithSystemToken) { request ->
                    if (request.url.encodedPath.contains("exchange")) {
                        respondJson("\"${altinnTestToken(3600)}\"")
                    } else {
                        respondJson(body)
                    }
                }.use {
                    val failure = client(it).authorize(System("synthetic-system-user"), setOf(ORGANIZATION), "resource")
                        .shouldBeInstanceOf<UpstreamResult.Failure>().failure
                    assertSoftly(failure) {
                        upstream shouldBe ALTINN_PDP
                        stage shouldBe UpstreamFailureStage.RESPONSE
                        status shouldBe 200
                    }
                }
            }
        }

        listOf("texas", "altinn-authentication").forEach { upstream ->
            test("$upstream token failure is propagated unchanged without PDP request") {
                val failure = UpstreamFailure(UpstreamName(upstream), UpstreamFailureStage.TOKEN_EXCHANGE, 503, IOException())
                val provider = mockk<AltinnTokenSource>()
                coEvery { provider.token(any()) } returns UpstreamResult.Failure(failure)
                upstreamHttpClient(respondWithSystemToken) { error("PDP must not be called") }.use {
                    client(it, provider).authorize(System("synthetic-system-user"), setOf(ORGANIZATION), "resource")
                        .shouldBeInstanceOf<UpstreamResult.Failure>().failure shouldBeSameInstanceAs failure
                }
            }
        }

        test("PDP cancellation is rethrown") {
            val cancelled = CancellationException("Cancelled")
            upstreamHttpClient(respondWithSystemToken) { request ->
                if (request.url.encodedPath.contains("exchange")) {
                    respondJson("\"${altinnTestToken(3600)}\"")
                } else {
                    throw cancelled
                }
            }.use {
                shouldThrow<CancellationException> {
                    client(it).authorize(System("synthetic-system-user"), setOf(ORGANIZATION), "resource")
                }.message shouldBe cancelled.message
            }
        }

        test("PDP body cancellation is rethrown") {
            val cancelled = CancellationException("Cancelled")
            upstreamHttpClient(respondWithSystemToken) { request ->
                if (request.url.encodedPath.contains("exchange")) {
                    respondJson("\"${altinnTestToken(3600)}\"")
                } else {
                    respondJson("""{"Response":[{"Decision":"Permit"}]}""")
                }
            }.use {
                it.responsePipeline.intercept(HttpResponsePipeline.Receive) {
                    if (subject.expectedType.type == AltinnAuthorizationResponse::class) throw cancelled
                }
                shouldThrow<CancellationException> {
                    client(it).authorize(System("synthetic-system-user"), setOf(ORGANIZATION), "resource")
                } shouldBeSameInstanceAs cancelled
            }
        }
    })

private val ORGANIZATION = faker.orgnummer()

private fun client(httpClient: HttpClient, provider: AltinnTokenSource = TexasAltinnTokenFetcher(texasHttpClient(httpClient), httpClient, "https://altinn.test")) = HttpAltinnAuthorizationClient(
    "https://altinn.test",
    httpClient,
    provider,
    "synthetic-subscription-key",
)
