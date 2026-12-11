package no.nav.syfo.person.infrastructure.kafka

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import no.nav.person.pdl.aktor.v2.Aktor
import no.nav.person.pdl.aktor.v2.Identifikator
import no.nav.syfo.faker
import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.person.domain.PersonalIdentificationNumberSet.UnresolvedReason
import org.apache.kafka.clients.consumer.ConsumerRecord
import no.nav.person.pdl.aktor.v2.Type as IdentType

class PdlAktorRecordParserTest :
    FunSpec({
        test("a current and a historical folkeregisterident form an identifier set with the record's offset") {
            val current = faker.fnr()
            val historical = faker.dnummer()

            val parsed = parsePdlAktorRecord(
                aktorRecord(folkeregisterident(historical, current = false), folkeregisterident(current), offset = 123L),
            ).shouldBeInstanceOf<ParsedPdlAktorRecord.IdentifierSet>()

            parsed.identifiers.current shouldBe PersonalIdentificationNumber(current)
            parsed.identifiers.historical shouldBe setOf(PersonalIdentificationNumber(historical))
            parsed.offset shouldBe 123L
        }

        listOf(
            IdentType.AKTORID to AKTOR_ID,
            IdentType.NPID to faker.fnr(),
            IdentType.UKJENT to faker.fnr(),
        ).forEach { (type, value) ->
            test("a current $type is ignored") {
                val fnr = faker.fnr()

                val parsed = parsePdlAktorRecord(aktorRecord(folkeregisterident(fnr), Identifikator(value, type, true)))

                parsed.shouldBeInstanceOf<ParsedPdlAktorRecord.IdentifierSet>().identifiers.current shouldBe PersonalIdentificationNumber(fnr)
            }
        }

        test("a person with only an aktør-ID, an NPID and an unknown ident type has no folkeregisterident") {
            val record = aktorRecord(
                Identifikator(AKTOR_ID, IdentType.AKTORID, true),
                Identifikator(faker.fnr(), IdentType.NPID, true),
                Identifikator(faker.fnr(), IdentType.UKJENT, true),
            )

            parsePdlAktorRecord(record) shouldBe ParsedPdlAktorRecord.NoFolkeregisterident
        }

        test("a record without value is a tombstone") {
            parsePdlAktorRecord(aktorRecord(aktor = null)) shouldBe ParsedPdlAktorRecord.Tombstone
        }

        test("folkeregisteridenter without a current one are unresolved") {
            val record = aktorRecord(folkeregisterident(faker.fnr(), current = false), folkeregisterident(faker.dnummer(), current = false))

            parsePdlAktorRecord(record) shouldBe ParsedPdlAktorRecord.Unresolved(UnresolvedReason.NO_CURRENT)
        }

        test("several current folkeregisteridenter are unresolved") {
            val (first, second) = faker.distinctFnrs(2)

            parsePdlAktorRecord(aktorRecord(folkeregisterident(first), folkeregisterident(second))) shouldBe
                ParsedPdlAktorRecord.Unresolved(UnresolvedReason.SEVERAL_CURRENT)
        }

        listOf("historical" to false, "current" to true).forEach { (label, current) ->
            test("a $label folkeregisterident that is not 11 digits is invalid") {
                val record = aktorRecord(folkeregisterident(faker.fnr(), current = !current), folkeregisterident(faker.fnr().drop(1), current))

                parsePdlAktorRecord(record) shouldBe ParsedPdlAktorRecord.InvalidIdentifier
            }
        }
    })

private val AKTOR_ID = "0".repeat(12) + "1"

private fun folkeregisterident(value: String, current: Boolean = true) = Identifikator(value, IdentType.FOLKEREGISTERIDENT, current)

private fun aktorRecord(vararg identifiers: Identifikator, offset: Long = 0): ConsumerRecord<String, Aktor?> = aktorRecord(Aktor(identifiers.toList()), offset)

private fun aktorRecord(aktor: Aktor?, offset: Long = 0): ConsumerRecord<String, Aktor?> = ConsumerRecord(
    PdlAktorConsumer.PDL_AKTOR_TOPIC,
    0,
    offset,
    AKTOR_ID,
    aktor,
)
