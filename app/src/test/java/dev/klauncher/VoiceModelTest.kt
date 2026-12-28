package dev.klauncher

import java.io.ByteArrayInputStream
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VoiceModelTest {
    @get:Rule val temp = TemporaryFolder()
    private fun model() = VoiceModel(temp.root, 3,
        "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad") // SHA-256 of abc

    @Test fun verifiedBytesAloneBecomeTheLiveModel() = runBlocking {
        val model = model()
        val progress = mutableListOf<Int>()
        assertFalse(model.installed)
        model.install("abc".byteInputStream()) { progress.add(it) }
        assertEquals(100, progress.last())
        assertTrue(model.installed)
        assertEquals("abc", model.file.readText())
    }

    @Test fun wrongDigestShortAndLongStreamsCannotReplaceAnInstalledFile() {
        val model = model()
        runBlocking { model.install("abc".byteInputStream()) {} }
        for (value in listOf("aba", "ab", "abc" + "x".repeat(2048))) {
            val input = value.byteInputStream()
            assertThrows(VoiceModel.WrongModel::class.java) { runBlocking { model.install(input) {} } }
            assertEquals(value.length - minOf(value.length, 4), input.available())
            assertEquals("abc", model.file.readText())
            assertEquals(listOf(model.file), temp.root.listFiles()!!.toList())
        }
    }

    @Test fun cancellationAndProviderErrorsLeaveNoPartialFile() {
        val model = model()
        assertThrows(CancellationException::class.java) {
            runBlocking { model.install("abc".byteInputStream()) { throw CancellationException() } }
        }
        val broken = object : ByteArrayInputStream(byteArrayOf(1)) {
            override fun read(b: ByteArray, off: Int, len: Int): Int = throw IOException()
        }
        assertThrows(IOException::class.java) { runBlocking { model.install(broken) {} } }
        assertFalse(model.installed)
        assertTrue(temp.root.listFiles()!!.isEmpty())
    }
}
