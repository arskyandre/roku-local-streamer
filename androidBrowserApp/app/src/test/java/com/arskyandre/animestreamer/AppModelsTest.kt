package com.arskyandre.animestreamer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppModelsTest {
    @Test
    fun normalizeServerUrl_addsSchemeAndDefaultPort() {
        assertEquals("http://192.168.1.10:8080", normalizeServerUrl("192.168.1.10"))
    }

    @Test
    fun normalizeServerUrl_preservesExplicitPort() {
        assertEquals("http://media-pc:9000", normalizeServerUrl("http://media-pc:9000/"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun normalizeServerUrl_rejectsHttps() {
        normalizeServerUrl("https://192.168.1.10")
    }

    @Test(expected = IllegalArgumentException::class)
    fun normalizeServerUrl_rejectsPath() {
        normalizeServerUrl("http://192.168.1.10:8080/api/status")
    }

    @Test
    fun resumePosition_usesUsefulPartialProgress() {
        val progress = ProgressDto(
            positionSeconds = 120.0,
            durationSeconds = 1_000.0,
            percent = 12,
        )
        assertEquals(120.0, ProgressRules.resumePosition(progress), 0.0)
    }

    @Test
    fun resumePosition_ignoresTinyAndCompletedProgress() {
        assertEquals(
            0.0,
            ProgressRules.resumePosition(ProgressDto(positionSeconds = 9.9, durationSeconds = 100.0)),
            0.0,
        )
        assertEquals(
            0.0,
            ProgressRules.resumePosition(
                ProgressDto(positionSeconds = 40.0, durationSeconds = 100.0, completed = true),
            ),
            0.0,
        )
    }

    @Test
    fun completion_matchesServerThresholds() {
        assertTrue(ProgressRules.isCompleted(95.0, 100.0))
        assertTrue(ProgressRules.isCompleted(570.0, 600.0))
        assertFalse(ProgressRules.isCompleted(69.0, 100.0))
        assertFalse(ProgressRules.isCompleted(20.0, 0.0))
    }

    @Test
    fun percent_isClampedAndCompletionWins() {
        assertEquals(50, ProgressRules.percent(50.0, 100.0, false))
        assertEquals(100, ProgressRules.percent(500.0, 100.0, false))
        assertEquals(100, ProgressRules.percent(0.0, 0.0, true))
    }

    @Test
    fun discoveryValidation_requiresExpectedContract() {
        assertTrue(
            isValidDiscovery(
                DiscoveryResponse(
                    service = "roku-media-server",
                    version = 1,
                    name = "PC",
                    baseUrl = "http://192.168.1.10:8080",
                ),
            ),
        )
        assertFalse(
            isValidDiscovery(
                DiscoveryResponse(
                    service = "other",
                    version = 1,
                    name = "PC",
                    baseUrl = "http://192.168.1.10:8080",
                ),
            ),
        )
    }
}
