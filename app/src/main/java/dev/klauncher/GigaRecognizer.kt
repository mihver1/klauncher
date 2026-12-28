package dev.klauncher

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Serialize even across activity recreation. Release the native model after every utterance. */
internal object GigaRecognizer {
    private val lock = Mutex()

    suspend fun recognize(model: File, samples: ShortArray): String = withContext(Dispatchers.Default) {
        lock.withLock {
            if (samples.size < 4_000 || samples.none { it > 32 || it < -32 }) return@withLock ""
            val features = GigaFeatures.extract(samples)
            val frames = (features.size / GigaFeatures.BANDS).toLong()
            ensureActive()
            val env = OrtEnvironment.getEnvironment()
            OrtSession.SessionOptions().use { options ->
                // Building a fully optimized graph on every short request raises peak native memory.
                options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
                options.setIntraOpNumThreads(2)
                options.setInterOpNumThreads(1)
                options.setMemoryPatternOptimization(false)
                options.setCPUArenaAllocator(false)
                env.createSession(model.absolutePath, options).use { session ->
                    ensureActive()
                    val shape = longArrayOf(1, GigaFeatures.BANDS.toLong(), frames)
                    OnnxTensor.createTensor(env, FloatBuffer.wrap(features), shape).use { mel ->
                        OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(frames)), longArrayOf(1)).use { lengths ->
                            run(session, mapOf("features" to mel, "feature_lengths" to lengths))
                        }
                    }
                }
            }
        }
    }

    // Thread interruption alone cannot stop a native inference. Guard the JNI handle against
    // cancellation racing close(), and do not release inputs or session until run() returns.
    private suspend fun run(session: OrtSession, inputs: Map<String, OnnxTensor>): String =
        suspendCancellableCoroutine { result ->
            val options = OrtSession.RunOptions()
            var closed = false
            result.invokeOnCancellation {
                synchronized(options) {
                    if (!closed) try { options.setTerminate(true) } catch (_: OrtException) { /* Already stopped. */ }
                }
            }
            try {
                if (result.isActive) session.run(inputs, options).use { outputs ->
                    val scores = (outputs[0] as OnnxTensor).floatBuffer
                    result.resumeWith(Result.success(decodeGigaCtc(scores)))
                }
            } catch (e: OrtException) {
                result.resumeWith(Result.failure(e))
            } finally {
                synchronized(options) {
                    closed = true
                    options.close()
                }
            }
        }
}
