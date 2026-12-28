package dev.klauncher

import org.junit.Assert.assertEquals
import org.junit.Test

class PressGateTest {
    private val events = mutableListOf<String>()
    private val gate = PressGate(
        type = { events += "type:$it" },
        hold = { events += "hold:$it" },
        showHub = { events += if (it) "show" else "hide" },
    )

    @Test fun tapUsesLocalizedCharacterOnReleaseOnly() {
        gate.down('T', 'е', 0)
        assertEquals(emptyList<String>(), events)
        gate.up('T', 299)
        gate.timeout()
        assertEquals(listOf("type:е"), events)
    }

    @Test fun holdUsesPhysicalKeyExactlyOnce() {
        gate.down('T', 'е', 10)
        gate.timeout()
        gate.timeout()
        gate.up('T', 500)
        assertEquals(listOf("hold:T"), events)
    }

    @Test fun delayedTimerAndOverlappingKeys() {
        gate.down('T', 't', 0)
        gate.up('T', PressGate.HOLD_MS)
        gate.down('E', 'e', 400)
        gate.interrupt()
        gate.up('E', 520)
        assertEquals(listOf("hold:T", "type:e"), events)
    }

    @Test fun spaceTapStaysOpenButPeekIsMomentary() {
        gate.down(' ', ' ', 100)
        gate.up(' ', 150)
        assertEquals(listOf("show"), events)
        events.clear()
        gate.down(' ', ' ', 200)
        gate.up(' ', 600)
        assertEquals(listOf("show", "hide"), events)
    }

    @Test fun actingDuringPeekKeepsHubOpen() {
        gate.down(' ', ' ', 0)
        gate.interrupt()
        gate.up(' ', 501)
        assertEquals(listOf("show"), events)
    }

    @Test fun cancellationDoesNotLaunchOrInsertText() {
        gate.down('A', 'a', 0)
        gate.cancel()
        gate.timeout()
        gate.up('A', 400)
        gate.down('B', 'b', 500)
        gate.up('B', 1000, cancelled = true)
        gate.down(' ', ' ', 1100)
        gate.cancel()
        assertEquals(listOf("show", "hide"), events)
    }
}
