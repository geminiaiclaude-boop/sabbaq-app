package app.sabbaq.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The offer copy's logic is tested here (which state applies, the value bounds, trial handling).
 * The displayed words live in string resources and are resolved by the composable helpers, so
 * this asserts the decided [OnboardingOfferKind] and numbers, not any language's text.
 */
class OnboardingModelsTest {
    private val availableOffer = OnboardingOffer(
        trialEnabled = true,
        trialDays = 7,
        priceMinor = 1875,
        currency = "SAR",
        subscriptionDays = 30
    )

    @Test
    fun `onboarding destinations form a complete forward and backward chain`() {
        assertTrue(OnboardingPage.INTRODUCTION.next() == OnboardingPage.FEATURES)
        assertTrue(OnboardingPage.FEATURES.next() == OnboardingPage.HOW_IT_WORKS)
        assertTrue(OnboardingPage.HOW_IT_WORKS.next() == null)
        assertTrue(OnboardingPage.HOW_IT_WORKS.previous() == OnboardingPage.FEATURES)
        assertTrue(OnboardingPage.FEATURES.previous() == OnboardingPage.INTRODUCTION)
        assertTrue(OnboardingPage.INTRODUCTION.previous() == null)
    }

    @Test
    fun `the copy uses the current offer rather than a built-in trial`() {
        val copy = onboardingOfferCopy(availableOffer)

        assertEquals(OnboardingOfferKind.TRIAL, copy.kind)
        assertTrue(copy.hasServerOffer)
        assertTrue(copy.canShowTrialJourney)
        assertEquals(7, copy.trialDays)
        assertEquals(30, copy.subscriptionDays)
        assertEquals(1875, copy.priceMinor)
    }

    @Test
    fun `unavailable offer stays general and does not invent a trial`() {
        val copy = onboardingOfferCopy(null)

        assertEquals(OnboardingOfferKind.DISCOVER, copy.kind)
        assertFalse(copy.hasServerOffer)
        assertFalse(copy.canShowTrialJourney)
        assertEquals(0, copy.trialDays)
    }

    @Test
    fun `an out-of-bounds offer is rejected and falls back to discover`() {
        assertEquals(OnboardingOfferKind.DISCOVER,
            onboardingOfferCopy(availableOffer.copy(currency = "USD")).kind)
        assertEquals(OnboardingOfferKind.DISCOVER,
            onboardingOfferCopy(availableOffer.copy(priceMinor = 0)).kind)
        assertEquals(OnboardingOfferKind.DISCOVER,
            onboardingOfferCopy(availableOffer.copy(subscriptionDays = 400)).kind)
        assertEquals(OnboardingOfferKind.DISCOVER,
            onboardingOfferCopy(availableOffer.copy(trialEnabled = true, trialDays = 0)).kind)
    }

    @Test
    fun `disabled trial is a subscription-only offer, not a duration`() {
        val copy = onboardingOfferCopy(availableOffer.copy(trialEnabled = false, trialDays = 0))

        assertEquals(OnboardingOfferKind.SUBSCRIPTION_ONLY, copy.kind)
        assertTrue(copy.hasServerOffer)
        assertFalse(copy.canShowTrialJourney)
    }

    /** Audit A5-09: a Jordanian offer shows, in dinars; any other currency is no offer. */
    @Test fun `a dinar offer is shown with its currency`() {
        val copy = onboardingOfferCopy(availableOffer.copy(currency = "jod"))
        assertTrue(copy.hasServerOffer)
        assertEquals("JOD", copy.currency)
        assertFalse(onboardingOfferCopy(availableOffer.copy(currency = "EUR")).hasServerOffer)
    }
}
