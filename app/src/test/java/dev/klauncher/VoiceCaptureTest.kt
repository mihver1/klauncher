package dev.klauncher

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceCaptureTest {
    private class Input(val readBlock: (ShortArray, Int, Int) -> Int) : VoiceCapture.Input {
        var closed = false
        override fun start() = Unit
        override fun read(samples: ShortArray, offset: Int, count: Int) = readBlock(samples, offset, count)
        override fun close() { closed = true }
    }

    @Test fun stoppedBeforeStartNeverOpensMicrophone() = runBlocking {
        val capture = VoiceCapture(open = { error("unexpected open") })
        capture.stop()
        assertArrayEquals(shortArrayOf(), capture.record())
    }

    @Test fun stopReturnsOnlyCapturedSamples() = runBlocking {
        lateinit var capture: VoiceCapture
        val input = Input { samples, offset, _ ->
            samples[offset] = if (offset == 0) Short.MIN_VALUE else Short.MAX_VALUE
            if (offset > 0) capture.stop()
            1
        }
        capture = VoiceCapture({ input }) { 0L }
        assertArrayEquals(shortArrayOf(Short.MIN_VALUE, Short.MAX_VALUE), capture.record())
        assertTrue(input.closed)
    }

    @Test fun bothSampleCountAndElapsedTimeAreBounded() = runBlocking {
        val fast = Input { _, _, count -> count }
        assertEquals(240_000, VoiceCapture({ fast }) { 0L }.record().size)
        var time = 0L
        val slow = Input { _, _, _ -> time += 1_000L; 1 }
        assertEquals(15, VoiceCapture({ slow }) { time }.record().size)
        assertTrue(fast.closed && slow.closed)
    }

    @Test fun stalledAndFailedReadsReleaseInput() {
        for (result in listOf(0, -1)) {
            var time = 0L
            val input = Input { _, _, _ -> time += 2_000L; result }
            assertThrows(IllegalStateException::class.java) {
                runBlocking { VoiceCapture({ input }) { time }.record() }
            }
            assertTrue(input.closed)
        }
    }

    @Test fun cancellationWhileWaitingForAudioReleasesInput() = runBlocking {
        withTimeout(2_000L) {
            val started = CompletableDeferred<Unit>()
            val input = Input { _, _, _ -> started.complete(Unit); 0 }
            val job = launch { VoiceCapture({ input }) { 0L }.record() }
            started.await()
            job.cancelAndJoin()
            assertTrue(input.closed)
        }
    }
}
