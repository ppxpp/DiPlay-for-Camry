package com.shilapi.xcertplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StartupPhonePickerBootDecisionTest {
    private fun candidate(address: String, name: String, present: Boolean, connected: Boolean) =
        StartupPhonePicker.BootCandidate(address, name, present, connected)

    @Test fun emptyListFallsBackToTheLastConnectedAddress() {
        assertEquals(
            StartupPhonePicker.BootDecision.Auto("AA:00:00:00:00:01"),
            StartupPhonePicker.decideBoot(emptyList(), "AA:00:00:00:00:01"),
        )
        assertEquals(
            StartupPhonePicker.BootDecision.Auto(""),
            StartupPhonePicker.decideBoot(emptyList(), null),
        )
    }

    @Test fun theLastConnectedPhoneIsTheDefaultEvenWhenItIsNotTheFirstEntry() {
        val alex = candidate("AA:00:00:00:00:01", "Alex", false, false)
        val sam = candidate("AA:00:00:00:00:02", "Sam", false, false)
        assertEquals(
            StartupPhonePicker.BootDecision.Auto(sam.address),
            StartupPhonePicker.decideBoot(listOf(alex, sam), sam.address),
        )
    }

    @Test fun severalPresentPhonesAskWithTheLastConnectedFirst() {
        val alex = candidate("AA:00:00:00:00:01", "Alex", true, true)
        val sam = candidate("AA:00:00:00:00:02", "Sam", true, true)
        val decision = StartupPhonePicker.decideBoot(listOf(alex, sam), sam.address)
        assertTrue(decision is StartupPhonePicker.BootDecision.Ask)
        val ask = decision as StartupPhonePicker.BootDecision.Ask
        assertEquals(sam.address, ask.fallbackAddress)
        assertEquals(listOf(sam.address, alex.address), ask.choices.map { it.address })
    }

    @Test fun onePresentPhoneIsPickedAutomatically() {
        val alex = candidate("AA:00:00:00:00:01", "Alex", true, true)
        val sam = candidate("AA:00:00:00:00:02", "Sam", false, false)
        assertEquals(
            StartupPhonePicker.BootDecision.Auto(alex.address),
            StartupPhonePicker.decideBoot(listOf(alex, sam), sam.address),
        )
    }

    @Test fun nothingPresentFallsBackToTheDefaultInsteadOfAsking() {
        val alex = candidate("AA:00:00:00:00:01", "Alex", false, false)
        val sam = candidate("AA:00:00:00:00:02", "Sam", false, false)
        assertEquals(
            StartupPhonePicker.BootDecision.Auto(alex.address),
            StartupPhonePicker.decideBoot(listOf(alex, sam), alex.address),
        )
    }
}
