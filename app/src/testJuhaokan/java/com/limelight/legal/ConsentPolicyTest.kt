package com.limelight.legal

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConsentPolicyTest {
    @Test
    fun consentIsValidOnlyForTheVersionThatGaveIt() {
        assertTrue(ConsentPolicy.isConsentValid(consentedVersionCode = 120, consentedLegalRevision = 1, currentVersionCode = 120, currentLegalRevision = 1))
        assertFalse(ConsentPolicy.isConsentValid(consentedVersionCode = 119, consentedLegalRevision = 1, currentVersionCode = 120, currentLegalRevision = 1))
        assertFalse(ConsentPolicy.isConsentValid(consentedVersionCode = 121, consentedLegalRevision = 1, currentVersionCode = 120, currentLegalRevision = 1))
        assertFalse("读不到版本号时不能当作已同意", ConsentPolicy.isConsentValid(consentedVersionCode = 0, consentedLegalRevision = 1, currentVersionCode = 0, currentLegalRevision = 1))
    }

    @Test
    fun consentIsValidOnlyForTheLegalTextThatWasShown() {
        assertTrue(ConsentPolicy.isConsentValid(consentedVersionCode = 120, consentedLegalRevision = 2, currentVersionCode = 120, currentLegalRevision = 2))
        assertFalse(ConsentPolicy.isConsentValid(consentedVersionCode = 120, consentedLegalRevision = 1, currentVersionCode = 120, currentLegalRevision = 2))
    }

    @Test
    fun aFreshInstallHasNoConsent() {
        assertFalse(ConsentPolicy.isConsentValid(consentedVersionCode = 0, consentedLegalRevision = 0, currentVersionCode = 120, currentLegalRevision = 1))
    }
}
