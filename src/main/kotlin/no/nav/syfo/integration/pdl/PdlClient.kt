package no.nav.syfo.integration.pdl

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.HttpHeaders
import no.nav.syfo.platform.auth.texas.client.TexasHttpClient
import no.nav.syfo.platform.upstream.UpstreamError
import no.nav.syfo.platform.upstream.UpstreamFailure
import no.nav.syfo.platform.upstream.UpstreamFailureStage
import no.nav.syfo.platform.upstream.UpstreamName
import no.nav.syfo.platform.upstream.UpstreamResult
import no.nav.syfo.platform.upstream.decodeUpstream
import no.nav.syfo.platform.upstream.getOrElse
import no.nav.syfo.platform.upstream.requestUpstream
import org.intellij.lang.annotations.Language

private const val BEHANDLINGSNUMMER_NARMESTELEDER = "B506"
private const val PDL_BEHANDLINGSNUMMER_HEADER = "behandlingsnummer"
internal val PDL = UpstreamName("pdl")

@Language("GraphQL")
private val getPersonQuery =
    $$"""
    query($ident: ID!){
      person: hentPerson(ident: $ident) {
        navn(historikk: false) {
          fornavn
          mellomnavn
          etternavn
        }
        foedselsdato { foedselsdato }
      }
      identer: hentIdenter(ident: $ident, historikk: true) {
          identer {
            ident,
            historisk,
            gruppe
          }
        }
    }
"""
        .trimIndent()

interface PdlClient {
    suspend fun getPerson(ident: String): UpstreamResult<PdlPerson?>
    suspend fun getPersonBolk(idents: List<String>): UpstreamResult<GetPersonBolkResponse>
}

class HttpPdlClient(
    private val httpClient: HttpClient,
    private val pdlBaseUrl: String,
    private val texasHttpClient: TexasHttpClient,
    private val scope: String
) : PdlClient {
    companion object {
        private val getPersonBolkQuery =
            HttpPdlClient::class.java.getResource("/graphql/hentPersonBolk.graphql")
                ?.readText()
                ?: throw IllegalStateException("Could not load hentPersonBolk.graphql")
    }

    override suspend fun getPerson(ident: String): UpstreamResult<PdlPerson?> {
        val request = GetPersonRequest(query = getPersonQuery, variables = GetPersonVariables(ident = ident))
        val response = postQuery<GetPersonResponse>(request).getOrElse { return UpstreamResult.Failure(it) }
        val errors = response.errors.orEmpty()

        return when {
            errors.isEmpty() -> response.toPdlPerson()
            errors.all { it.meansPersonNotFound() } -> UpstreamResult.Success(null)
            else -> graphQlFailure(errors.map { it.toUpstreamError() })
        }
    }

    override suspend fun getPersonBolk(idents: List<String>): UpstreamResult<GetPersonBolkResponse> {
        val request = GetPersonBolkRequest(query = getPersonBolkQuery, variables = GetPersonBolkVariables(identer = idents))
        val response = postQuery<GetPersonBolkResponse>(request).getOrElse { return UpstreamResult.Failure(it) }

        return if (response.data?.hentPersonBolk != null) {
            UpstreamResult.Success(response)
        } else {
            graphQlFailure(response.errors.orEmpty().map { it.toUpstreamError() }.ifEmpty { listOf(INCOMPLETE_RESPONSE) })
        }
    }

    private suspend inline fun <reified T> postQuery(request: Any): UpstreamResult<T> {
        val token = texasHttpClient.azureAdSystemToken(scope, PDL).getOrElse { return UpstreamResult.Failure(it) }

        val response = requestUpstream(PDL) {
            httpClient.post(pdlBaseUrl) {
                setBody(request)
                bearerAuth(token)
                header(PDL_BEHANDLINGSNUMMER_HEADER, BEHANDLINGSNUMMER_NARMESTELEDER)
                header(HttpHeaders.ContentType, "application/json")
            }
        }.getOrElse { return UpstreamResult.Failure(it) }

        return response.decodeUpstream(PDL) { body<T>() }
    }
}

private val INCOMPLETE_RESPONSE = UpstreamError("incomplete_response")

// PDL answers GraphQL errors with HTTP 200.
private fun pdlResponseFailure(errors: List<UpstreamError>) = UpstreamFailure(PDL, UpstreamFailureStage.RESPONSE, 200, errors = errors)

private fun graphQlFailure(errors: List<UpstreamError>) = UpstreamResult.Failure(pdlResponseFailure(errors))

private fun incompleteResponse() = graphQlFailure(listOf(INCOMPLETE_RESPONSE))

internal enum class UnresolvedFolkeregisteridentDetail(val value: String) {
    NO_CURRENT("no_current"),
    SEVERAL_CURRENT("several_current"),
}

internal fun unresolvedFolkeregisteridentFailure(detail: UnresolvedFolkeregisteridentDetail): UpstreamFailure = pdlResponseFailure(
    listOf(UpstreamError("unresolved_folkeregisterident", detail = detail.value)),
)

private fun ResponseError.meansPersonNotFound(): Boolean = extensions?.code == "not_found" || (extensions?.code == "bad_request" && extensions.id == "ugyldig_ident")

private fun GetPersonResponse.toPdlPerson(): UpstreamResult<PdlPerson?> {
    val person = data?.person ?: return incompleteResponse()
    val rows = data.identer?.identer ?: return incompleteResponse()
    val identer = rows.map { row ->
        if (row == null || row.historisk == null) return incompleteResponse()
        Ident(ident = row.ident, historisk = row.historisk, gruppe = row.gruppe)
    }
    return UpstreamResult.Success(PdlPerson(person, identer))
}
