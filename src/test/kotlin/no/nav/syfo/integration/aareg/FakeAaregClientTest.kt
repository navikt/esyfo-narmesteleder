package no.nav.syfo.integration.aareg

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.maps.shouldNotBeEmpty

class FakeAaregClientTest :
    FunSpec({
        test("loads employment from the local development fixture") {
            FakeAaregClient().arbeidsForholdForIdent.shouldNotBeEmpty()
        }
    })
