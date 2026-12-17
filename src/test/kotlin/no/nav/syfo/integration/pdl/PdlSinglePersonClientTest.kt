package no.nav.syfo.integration.pdl

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.ktor.client.engine.mock.MockRequestHandler
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.statement.HttpResponsePipeline
import io.ktor.http.HttpStatusCode
import no.nav.syfo.faker
import no.nav.syfo.integration.respondJson
import no.nav.syfo.integration.respondWithSystemToken
import no.nav.syfo.integration.texasHttpClient
import no.nav.syfo.integration.upstreamHttpClient
import no.nav.syfo.platform.upstream.UpstreamError
import no.nav.syfo.platform.upstream.UpstreamFailure
import no.nav.syfo.platform.upstream.UpstreamFailureStage
import no.nav.syfo.platform.upstream.UpstreamResult
import java.io.IOException
import java.net.SocketTimeoutException
import kotlin.coroutines.cancellation.CancellationException

class PdlSinglePersonClientTest :
    FunSpec({
        test("full data without errors gives Success") {
            val result = lookup { respondJson("""{"data":$FULL_DATA}""") }

            result.shouldBeInstanceOf<UpstreamResult.Success<PdlPerson?>>().value shouldBe PdlPerson(
                PersonResponse(listOf(Navn("Test", null, "Person")), foedselsdato = emptyList()),
                listOf(Ident(SYNTHETIC_IDENT, historisk = false, Ident.GRUPPE_IDENT_FNR)),
            )
        }

        test("all identer are passed on with historisk, whatever the order") {
            val dnummer = faker.dnummer()
            val formerFnr = faker.fnr()
            val identerJson = """
                [
                {"ident":"$dnummer","historisk":true,"gruppe":"FOLKEREGISTERIDENT"},
                {"ident":"$SYNTHETIC_IDENT","historisk":false,"gruppe":"FOLKEREGISTERIDENT"},
                {"ident":"$formerFnr","historisk":true,"gruppe":"FOLKEREGISTERIDENT"},
                {"ident":"1000000000001","historisk":false,"gruppe":"AKTORID"}
                ]
            """.trimIndent()

            val result = lookup { respondJson(personResponseJson(identerJson)) }

            result.shouldBeInstanceOf<UpstreamResult.Success<PdlPerson?>>().value?.identer shouldBe listOf(
                Ident(dnummer, historisk = true, Ident.GRUPPE_IDENT_FNR),
                Ident(SYNTHETIC_IDENT, historisk = false, Ident.GRUPPE_IDENT_FNR),
                Ident(formerFnr, historisk = true, Ident.GRUPPE_IDENT_FNR),
                Ident("1000000000001", historisk = false, "AKTORID"),
            )
        }

        test("the query asks for identer with history") {
            var query = ""
            lookup { request ->
                query = jacksonObjectMapper().readTree(request.body.toByteArray())["query"].asText()
                respondJson("""{"data":$FULL_DATA}""")
            }
            query.replace(Regex("\\s+"), " ") shouldContain
                "hentIdenter(ident: \$ident, historikk: true) { identer { ident, historisk, gruppe } }"
        }

        listOf(
            "missing historisk" to """[{"ident":"$SYNTHETIC_IDENT","gruppe":"FOLKEREGISTERIDENT"}]""",
            "null historisk" to """[{"ident":"$SYNTHETIC_IDENT","historisk":null,"gruppe":"FOLKEREGISTERIDENT"}]""",
            "null ident row" to """[{"ident":"$SYNTHETIC_IDENT","historisk":false,"gruppe":"FOLKEREGISTERIDENT"},null]""",
        ).forEach { (case, identerJson) ->
            test("$case gives an incomplete response failure without exposing the ident") {
                val failure = lookup { respondJson(personResponseJson(identerJson)) }.failure()

                failure.errors shouldBe listOf(UpstreamError("incomplete_response"))
                failure.toString() shouldNotContain SYNTHETIC_IDENT
            }
        }

        listOf(
            "missing navn" to """{"foedselsdato":[]}""",
            "null navn" to """{"navn":null,"foedselsdato":[]}""",
            "null foedselsdato entry" to """{"navn":[],"foedselsdato":[null]}""",
        ).forEach { (case, personJson) ->
            test("$case gives a response decoding failure") {
                val failure = lookup { respondJson("""{"data":{"person":$personJson,"identer":{"identer":[]}}}""") }.failure()
                failure.assertMetadata(UpstreamFailureStage.RESPONSE, 200)
                failure.cause?.javaClass?.simpleName shouldBe "JsonConvertException"
            }
        }

        test("4xx gives a RESPONSE failure with status") {
            lookup { respondJson("{}", HttpStatusCode.BadRequest) }.failure().assertMetadata(UpstreamFailureStage.RESPONSE, 400)
        }

        test("5xx gives a RESPONSE failure with status") {
            lookup { respondJson("{}", HttpStatusCode.ServiceUnavailable) }.failure().assertMetadata(UpstreamFailureStage.RESPONSE, 503)
        }

        test("timeout gives a REQUEST failure") {
            lookup { throw SocketTimeoutException("private-canary") }.failure().assertMetadata(UpstreamFailureStage.REQUEST, null)
        }

        test("IO failure gives a REQUEST failure") {
            lookup { throw IOException("private-canary") }.failure().assertMetadata(UpstreamFailureStage.REQUEST, null)
        }

        test("GraphQL errors include code detail dot-joined path and message only for PDL-specific errors") {
            val failure = lookup {
                respondJson(
                    """{"errors":[
                {"message":"Mangler behandlingsnummer","extensions":{"code":"bad_request","id":"missing_behandlingsnummer"},"path":["hentPerson","navn"]},
                {"message":"Ukjent problem oppsto","extensions":{"code":"server_error"},"path":["hentIdenter"]},
                {"message":"private-canary $SYNTHETIC_IDENT"}
                ]}""",
                )
            }.failure()
            failure.assertMetadata(UpstreamFailureStage.RESPONSE, 200)
            failure.cause shouldBe null
            failure.errors shouldBe listOf(
                UpstreamError("bad_request", "missing_behandlingsnummer", "hentPerson.navn", "Mangler behandlingsnummer"),
                UpstreamError("server_error", path = "hentIdenter", message = "Ukjent problem oppsto"),
                UpstreamError("unknown"),
            )
            failure.errors.toString() shouldNotContain "private-canary"
            failure.errors.toString() shouldNotContain SYNTHETIC_IDENT
        }

        test("PDL error message is truncated") {
            val message = "x".repeat(300)
            lookup { respondJson("""{"errors":[{"message":"$message","extensions":{"code":"server_error"}}]}""") }
                .failure().errors.single().message shouldBe "x".repeat(200)
        }

        test("not_found gives Success null") {
            lookup { respondJson("""{"errors":[{"extensions":{"code":"not_found"}}]}""") } shouldBe UpstreamResult.Success(null)
        }

        test("bad_request with ugyldig_ident gives Success null") {
            lookup { respondJson("""{"errors":[{"extensions":{"code":"bad_request","id":"ugyldig_ident"}}]}""") } shouldBe UpstreamResult.Success(null)
        }

        test("a mix of not_found and invalid ident gives Success null even with data") {
            lookup {
                respondJson("""{"data":$FULL_DATA,"errors":[{"extensions":{"code":"not_found"}},{"extensions":{"code":"bad_request","id":"ugyldig_ident"}}]}""")
            } shouldBe UpstreamResult.Success(null)
        }

        test("bad_request without ugyldig_ident gives Failure") {
            lookup { respondJson("""{"errors":[{"extensions":{"code":"bad_request"}}]}""") }.failure().errors shouldBe listOf(UpstreamError("bad_request"))
        }

        test("an error wins alongside full data and not_found") {
            lookup {
                respondJson("""{"data":$FULL_DATA,"errors":[{"extensions":{"code":"not_found"}},{"extensions":{"code":"unauthorized"}}]}""")
            }.failure().errors shouldBe listOf(UpstreamError("not_found"), UpstreamError("unauthorized"))
        }

        test("invalid JSON gives a RESPONSE failure with response status") {
            val failure = lookup { respondJson("{invalid-json") }.failure()
            failure.assertMetadata(UpstreamFailureStage.RESPONSE, 200)
            failure.cause?.javaClass?.simpleName shouldBe "JsonConvertException"
        }

        test("response without data gives incomplete_response") {
            lookup { respondJson("{}") }.failure().errors shouldBe listOf(UpstreamError("incomplete_response"))
        }

        test("response without person gives incomplete_response") {
            lookup { respondJson("""{"data":{"identer":{"identer":[]}}}""") }.failure().errors shouldBe listOf(UpstreamError("incomplete_response"))
        }

        test("response without identer gives incomplete_response") {
            lookup { respondJson("""{"data":{"person":{"navn":[],"foedselsdato":[]}}}""") }.failure().errors shouldBe listOf(UpstreamError("incomplete_response"))
        }

        test("token failure propagates TOKEN_EXCHANGE without requesting PDL") {
            upstreamHttpClient(
                token = { respondJson("""{"error":"invalid_target"}""", HttpStatusCode.BadRequest) },
                upstream = { error("PDL must not be requested") },
            ).use { http ->
                val failure = HttpPdlClient(http, "http://pdl", texasHttpClient(http), "api://pdl/.default")
                    .getPerson(SYNTHETIC_IDENT).failure()
                failure.stage shouldBe UpstreamFailureStage.TOKEN_EXCHANGE
                failure.upstream.value shouldBe "texas"
            }
        }

        test("CancellationException during the request is rethrown") {
            shouldThrow<CancellationException> { lookup { throw CancellationException("cancelled") } }
        }

        test("CancellationException while decoding the body is rethrown") {
            val cancelled = CancellationException("cancelled")
            var receivingBody = false
            upstreamHttpClient(respondWithSystemToken) { respondJson("""{"data":$FULL_DATA}""") }.use { http ->
                http.responsePipeline.intercept(HttpResponsePipeline.Receive) {
                    if (subject.expectedType.type == GetPersonResponse::class) {
                        receivingBody = true
                        throw cancelled
                    }
                }
                shouldThrow<CancellationException> {
                    HttpPdlClient(http, "http://pdl", texasHttpClient(http), "api://pdl/.default").getPerson(SYNTHETIC_IDENT)
                } shouldBe cancelled
            }
            receivingBody shouldBe true
        }

        test("CancellationException during token exchange is rethrown") {
            upstreamHttpClient(
                token = { throw CancellationException("cancelled") },
                upstream = { error("PDL must not be requested") },
            ).use { http ->
                shouldThrow<CancellationException> {
                    HttpPdlClient(http, "http://pdl", texasHttpClient(http), "api://pdl/.default").getPerson(SYNTHETIC_IDENT)
                }
            }
        }
    })

private val SYNTHETIC_IDENT = faker.fnr()
private const val PERSON_JSON = """{"navn":[{"fornavn":"Test","etternavn":"Person"}],"foedselsdato":[]}"""
private val FULL_DATA = """{"person":$PERSON_JSON,"identer":{"identer":[{"ident":"$SYNTHETIC_IDENT","historisk":false,"gruppe":"FOLKEREGISTERIDENT"}]}}"""

private fun personResponseJson(identerJson: String): String = """{"data":{"person":$PERSON_JSON,"identer":{"identer":$identerJson}}}"""

private suspend fun lookup(upstream: MockRequestHandler): UpstreamResult<PdlPerson?> = upstreamHttpClient(respondWithSystemToken, upstream).use { http ->
    HttpPdlClient(http, "http://pdl", texasHttpClient(http), "api://pdl/.default").getPerson(SYNTHETIC_IDENT)
}

private fun UpstreamResult<PdlPerson?>.failure() = shouldBeInstanceOf<UpstreamResult.Failure>().failure

private fun UpstreamFailure.assertMetadata(expectedStage: UpstreamFailureStage, expectedStatus: Int?) {
    upstream shouldBe PDL
    stage shouldBe expectedStage
    status shouldBe expectedStatus
    toString() shouldNotContain SYNTHETIC_IDENT
    toString() shouldNotContain "private-canary"
}
