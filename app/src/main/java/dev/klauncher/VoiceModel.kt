package dev.klauncher

import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Accept exactly one known standalone graph. Never give the native loader a document URI. */
internal class VoiceModel(
    private val directory: File,
    private val size: Long = 224_721_181L,
    private val sha256: String = "ceb61454e2e1a2dec5872cbac1de0fe0a4271d1148f6b26b5bda53ff30a12acd",
) {
    companion object {
        const val NAME = "v3_ctc.int8.onnx"
        const val DOWNLOAD = "https://huggingface.co/istupakov/gigaam-v3-onnx/resolve/" +
            "7f6d12bba540bd0b3bb1c198ad18d7e5b0f043c2/$NAME?download=true"
        private val importLock = Mutex()
    }

    val file = File(directory, NAME)
    val installed get() = file.isFile && file.length() == size
    class WrongModel : Exception()

    suspend fun install(source: InputStream, progress: suspend (Int) -> Unit) = withContext(Dispatchers.IO) {
        importLock.withLock {
            val partial = File(directory, "$NAME.part")
            try {
                val digest = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                var percent = 0
                partial.outputStream().use { output ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = source.read(buffer, 0, minOf(buffer.size.toLong(), size - total + 1).toInt())
                        if (count < 0) break
                        if (count == 0 || total + count > size) throw WrongModel()
                        digest.update(buffer, 0, count)
                        output.write(buffer, 0, count)
                        total += count
                        val next = (total * 100 / size).toInt()
                        if (next != percent) {
                            percent = next
                            progress(next)
                        }
                    }
                }
                val hash = digest.digest().joinToString("") { "%02x".format(it) }
                if (total != size || hash != sha256) throw WrongModel()
                currentCoroutineContext().ensureActive()
                // Same private directory and filesystem: an interrupted copy is never the live file.
                check(partial.renameTo(file))
            } finally {
                partial.delete()
            }
        }
    }
}
