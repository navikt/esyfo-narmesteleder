package no.nav.syfo

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class TestDataFakerTest :
    FunSpec({
        // Counts instead of listing, so a failure never prints an ident that may be valid.
        test("identWithInvalidControlDigit never gives a valid second control digit") {
            val idents = (0..999).map { identWithInvalidControlDigit("020390", "%03d".format(it)) }

            idents.count { ident ->
                ident.map(Char::digitToInt).zip(SECOND_CONTROL_DIGIT_CHECK_WEIGHTS, Int::times).sum() % 11 == 0
            } shouldBe 0
        }
    })

private val SECOND_CONTROL_DIGIT_CHECK_WEIGHTS = listOf(5, 4, 3, 2, 7, 6, 5, 4, 3, 2, 1)
