package com.shilin.cuoci

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HarvestPolicyTest {

    @Test
    fun explicitWordRowAcceptsCapitalizedHeadword() {
        assertTrue(HarvestPolicy.looksLikeHeadword("Congressional", true))
        assertTrue(
            HarvestPolicy.acceptCandidate(
                raw = "Congressional",
                byWordId = true,
                hasMeaning = false,
                knownWord = false
            )
        )
    }

    @Test
    fun genericUnknownLowercaseGarbageWithoutMeaningIsRejected() {
        // 基础词形无法区分随机字母串，最终接受策略必须再要求释义或词库命中。
        assertTrue(HarvestPolicy.looksLikeHeadword("djejkk", false))
        assertFalse(
            HarvestPolicy.acceptCandidate(
                raw = "djejkk",
                byWordId = false,
                hasMeaning = false,
                knownWord = false
            )
        )
    }

    @Test
    fun genericKnownWordOrChineseMeaningIsAccepted() {
        assertTrue(
            HarvestPolicy.acceptCandidate(
                raw = "aggressive",
                byWordId = false,
                hasMeaning = false,
                knownWord = true
            )
        )
        assertTrue(
            HarvestPolicy.acceptCandidate(
                raw = "ambition  理想，追求",
                byWordId = false,
                hasMeaning = true,
                knownWord = false
            )
        )
    }

    @Test
    fun partOfSpeechAndSingleLetterAreRejectedEvenForGenericNodes() {
        assertFalse(HarvestPolicy.looksLikeHeadword("adj", false))
        assertFalse(HarvestPolicy.looksLikeHeadword("v.", false))
        assertFalse(HarvestPolicy.looksLikeHeadword("a", true))
    }

    @Test
    fun screenSignatureIsOrderSensitiveAndNormalizesCase() {
        assertEquals(
            "ambition|ambitious",
            HarvestPolicy.screenSignature(listOf("Ambition", " ambitious "))
        )
        assertTrue(
            HarvestPolicy.screenSignature(listOf("a", "b")) !=
                HarvestPolicy.screenSignature(listOf("b", "a"))
        )
    }
}
