package dev.klauncher

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private const val RATE = 16_000
private const val LIMIT_SECONDS = 15

/** One foreground recording. Caller checks RECORD_AUDIO and cancels on pause or dismissal. */
internal class VoiceCapture(
    private val open: () -> Input = ::Microphone,
    private val now: () -> Long = SystemClock::elapsedRealtime,
) {
    @Volatile private var stopped = false

    fun stop() { stopped = true }

    suspend fun record(): ShortArray = withContext(Dispatchers.IO) {
        if (stopped) return@withContext ShortArray(0)
        open().use { input ->
            ensureActive()
            if (stopped) return@withContext ShortArray(0)
            input.start()
            val start = now()
            var lastData = start
            val samples = ShortArray(RATE * LIMIT_SECONDS)
            var used = 0
            while (!stopped && used < samples.size) {
                ensureActive()
                val time = now()
                if (time - start >= LIMIT_SECONDS * 1000L) break
                val count = input.read(samples, used, minOf(RATE / 20, samples.size - used))
                check(count >= 0) { "Audio input error: $count" }
                if (count == 0) {
                    check(time - lastData < 1_500L) { "Audio input stalled" }
                    delay(10)
                } else {
                    used += count
                    lastData = time
                }
            }
            samples.copyOf(used)
        }
    }

    interface Input : AutoCloseable {
        fun start()
        fun read(samples: ShortArray, offset: Int, count: Int): Int
    }
}

@SuppressLint("MissingPermission") // Foreground caller checks RECORD_AUDIO before record().
private class Microphone : VoiceCapture.Input {
    private val recorder: AudioRecord

    init {
        val channel = AudioFormat.CHANNEL_IN_MONO
        val encoding = AudioFormat.ENCODING_PCM_16BIT
        val minBytes = AudioRecord.getMinBufferSize(RATE, channel, encoding)
        check(minBytes > 0) { "Unsupported audio input" }
        recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, channel, encoding,
            maxOf(minBytes, RATE / 10 * Short.SIZE_BYTES),
        )
    }

    override fun start() {
        check(recorder.state == AudioRecord.STATE_INITIALIZED)
        recorder.startRecording()
        check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING)
    }

    override fun read(samples: ShortArray, offset: Int, count: Int): Int =
        recorder.read(samples, offset, count, AudioRecord.READ_NON_BLOCKING)

    override fun close() {
        try {
            if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) recorder.stop()
        } finally {
            recorder.release()
        }
    }
}
