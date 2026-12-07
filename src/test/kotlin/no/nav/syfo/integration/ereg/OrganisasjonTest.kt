package no.nav.syfo.integration.ereg

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import no.nav.syfo.faker
import no.nav.syfo.platform.local.JsonFixtureLoader

class OrganisasjonTest :
    FunSpec({
        val fixtureLoader = JsonFixtureLoader("classpath:fake-clients/ereg")

        context("Successfully deserializes from the Ereg API response") {
            test("Deserializes Organisasjon with organisasjonsledd") {
                val organization = fixtureLoader.loadOrNull<Organisasjon>("314602374.json")
                organization?.organisasjonsnummer shouldBe "314602374"
                organization?.inngaarIJuridiskEnheter shouldBe null
                organization?.driverVirksomheter shouldBe null
                organization?.bestaarAvOrganisasjonsledd shouldNotBe null
            }
            test("Deserializes Organisasjon with nested organisasjonsledd") {
                val organization = fixtureLoader.loadOrNull<Organisasjon>("311926279.json")
                organization?.organisasjonsnummer shouldBe "311926279"
                organization?.inngaarIJuridiskEnheter shouldBe null
                organization?.driverVirksomheter shouldBe null
                organization?.bestaarAvOrganisasjonsledd shouldNotBe null
            }
        }

        context("getForetrukketNavn") {
            test("getForetrukketNavn returns sammensattnavn if available") {
                val organization = fixtureLoader.loadOrNull<Organisasjon>("314602374.json")
                organization?.getForetrukketNavn() shouldBe "MUNTER GREI PIGGSVIN"
            }
            test("getForetrukketNavn returns navnlinje1 if sammensattnavn is not available") {
                val organization = fixtureLoader.loadOrNull<Organisasjon>("311926279.json")
                organization?.getForetrukketNavn() shouldBe "FIKTIV REGISTERENHET"
            }
        }
        context("aggregerOrgnummereFraHierarki") {
            test("Fetches all orgnummer for organisasjon, including juridiske enheter and organisasjonsledd") {
                val organization = fixtureLoader.loadOrNull<Organisasjon>("314602374.json")
                val orgnummerSet = organization?.aggregerOrgnummereFraHierarki()
                orgnummerSet shouldNotBe null
                orgnummerSet!!.sorted() shouldBe listOf("314602374", "310525790", "210259902").sorted()
            }

            test("Fetches all orgnummer for organisasjon with nested organisasjonsledd, including juridiske enheter and organisasjonsledd") {
                val organization = fixtureLoader.loadOrNull<Organisasjon>("311926279.json")
                val orgnummerSet = organization?.aggregerOrgnummereFraHierarki()
                orgnummerSet shouldNotBe null
                orgnummerSet!!.sorted() shouldBe listOf(
                    "311926279",
                    "211076573",
                    "211012206",
                    "211640782",
                    "211887457"
                ).sorted()
            }
        }

        context("orgnummerSet edge cases") {
            test("Returns only own orgnummer for a simple organisasjon without juridiske enheter and organisasjonsledd") {
                val own = faker.orgnummer()
                val organization = Organisasjon(organisasjonsnummer = own)

                organization.aggregerOrgnummereFraHierarki() shouldBe setOf(own)
            }

            test("Returns own orgnummer and juridiske enheter when organisasjonsledd is missing") {
                val (own, firstLegalEntity, secondLegalEntity) = List(3) { faker.orgnummer() }
                val organization = Organisasjon(
                    organisasjonsnummer = own,
                    inngaarIJuridiskEnheter = listOf(
                        Organisasjon(organisasjonsnummer = firstLegalEntity),
                        Organisasjon(organisasjonsnummer = secondLegalEntity),
                    ),
                )

                organization.aggregerOrgnummereFraHierarki() shouldBe setOf(own, firstLegalEntity, secondLegalEntity)
            }

            test("Includes organisasjonsledd orgnummer when organisasjonsledd has no juridiske enheter") {
                val (own, unit) = List(2) { faker.orgnummer() }
                val organization = Organisasjon(
                    organisasjonsnummer = own,
                    bestaarAvOrganisasjonsledd = listOf(
                        OrganisasjonsLeddWrapper(
                            organisasjonsledd = OrganisasjonsLedd(
                                organisasjonsnummer = unit,
                            ),
                        ),
                    ),
                )

                organization.aggregerOrgnummereFraHierarki() shouldBe setOf(own, unit)
            }

            test("Includes all juridiske enheter from an organisasjonsledd with multiple juridiske enheter") {
                val (own, unit, firstLegalEntity, secondLegalEntity) = List(4) { faker.orgnummer() }
                val organization = Organisasjon(
                    organisasjonsnummer = own,
                    bestaarAvOrganisasjonsledd = listOf(
                        OrganisasjonsLeddWrapper(
                            organisasjonsledd = OrganisasjonsLedd(
                                organisasjonsnummer = unit,
                                inngaarIJuridiskEnheter = listOf(
                                    Organisasjon(organisasjonsnummer = firstLegalEntity),
                                    Organisasjon(organisasjonsnummer = secondLegalEntity),
                                ),
                            ),
                        ),
                    ),
                )

                organization.aggregerOrgnummereFraHierarki() shouldBe setOf(own, unit, firstLegalEntity, secondLegalEntity)
            }

            test("Includes orgnummer from multiple organisasjonsledd on the same level") {
                val (own, firstUnit, secondUnit) = List(3) { faker.orgnummer() }
                val organization = Organisasjon(
                    organisasjonsnummer = own,
                    bestaarAvOrganisasjonsledd = listOf(
                        OrganisasjonsLeddWrapper(
                            organisasjonsledd = OrganisasjonsLedd(
                                organisasjonsnummer = firstUnit,
                            ),
                        ),
                        OrganisasjonsLeddWrapper(
                            organisasjonsledd = OrganisasjonsLedd(
                                organisasjonsnummer = secondUnit,
                            ),
                        ),
                    ),
                )

                organization.aggregerOrgnummereFraHierarki() shouldBe setOf(own, firstUnit, secondUnit)
            }

            test("Returns only own orgnummer when bestaarAvOrganisasjonsledd is empty list or null") {
                val (withEmptyList, withNull) = List(2) { faker.orgnummer() }
                val organizationWithEmptyList = Organisasjon(
                    organisasjonsnummer = withEmptyList,
                    bestaarAvOrganisasjonsledd = emptyList(),
                )
                val organizationWithNull = Organisasjon(
                    organisasjonsnummer = withNull,
                    bestaarAvOrganisasjonsledd = null,
                )

                organizationWithEmptyList.aggregerOrgnummereFraHierarki() shouldBe setOf(withEmptyList)
                organizationWithNull.aggregerOrgnummereFraHierarki() shouldBe setOf(withNull)
            }
        }
    })
