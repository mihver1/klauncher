package dev.klauncher

import java.nio.FloatBuffer
import kotlin.math.ln
import org.junit.Assert.*
import org.junit.Test

class GigaFeaturesTest {
    @Test fun htkLogMelMatchesIndependentNumpyRfftOnOverlappingWindows() {
        val audio = ShortArray(480) { ((97 * it * it + 11 * it) % 60001 - 30000).toShort() }
        // np.hanning(321)[:-1], 320-point rfft, |X|², 64 triangular HTK filters at 0..8000 Hz.
        val expected = floatArrayOf(
            1.327923f, 1.591041f, 2.571791f, 2.834908f, 1.717548f, 0.642372f, 1.474286f, 0.399110f,
            2.287934f, -1.165432f, 2.512821f, -0.345354f, 2.689068f, 0.156009f, 3.200651f, 1.298186f,
            1.828420f, 1.022215f, 0.525834f, 1.362308f, -1.807498f, 1.851959f, 0.643495f, 2.293004f,
            2.288025f, 2.613518f, 3.125491f, 2.880883f, 3.386054f, 3.271663f, 3.086582f, 3.900785f,
            3.266281f, 4.333308f, 3.211618f, 4.588350f, 2.307900f, 4.202012f, 1.479026f, 3.425174f,
            2.137360f, 2.968423f, 2.861156f, 2.639798f, 2.258001f, 4.205951f, 2.472900f, 4.846231f,
            2.694622f, 5.032180f, 2.637478f, 4.224765f, 4.096273f, 3.357485f, 4.416314f, 4.810661f,
            4.568062f, 5.363762f, 3.129405f, 4.624260f, 2.830735f, 3.543357f, 2.303953f, 4.674424f,
            3.608164f, 4.230448f, 3.869600f, 3.688357f, 3.076786f, 3.532224f, 2.982700f, 4.970814f,
            3.061582f, 5.102833f, 2.904816f, 5.702070f, 4.326935f, 4.374615f, 4.337188f, 4.033218f,
            3.427749f, 4.720712f, 4.181755f, 4.875285f, 4.128699f, 4.638694f, 3.209981f, 3.890577f,
            3.621428f, 4.186634f, 4.036523f, 4.812648f, 4.608363f, 4.739161f, 4.812553f, 4.877959f,
            4.896414f, 4.968128f, 5.281091f, 4.242839f, 5.132085f, 4.482413f, 4.700185f, 4.466922f,
            4.723856f, 4.649878f, 4.591410f, 4.368683f, 5.070823f, 4.811804f, 5.001141f, 3.989172f,
            5.761320f, 4.437400f, 5.549937f, 3.915056f, 6.016085f, 3.801951f, 5.391481f, 4.351522f,
            5.628017f, 4.559067f, 5.776291f, 4.305984f, 6.551640f, 4.678605f, 5.817756f, 3.935773f,
        )
        assertArrayEquals(expected, GigaFeatures.extract(audio), 0.0001f)
    }

    @Test fun windowsAreNotPaddedAndSilenceIsFinite() {
        assertThrows(IllegalArgumentException::class.java) { GigaFeatures.extract(ShortArray(319)) }
        assertArrayEquals(FloatArray(64) { ln(1e-9f) }, GigaFeatures.extract(ShortArray(479)), 0.00001f)
        assertEquals(1499 * 64, GigaFeatures.extract(ShortArray(240_000)).size)
    }

    @Test fun ctcBlankSeparatesRepeatedLettersAndZeroMeansSpace() {
        fun decode(vararg ids: Int): String {
            val scores = FloatArray(ids.size * 34) { if (ids[it / 34] == it % 34) -0.01f else -40f }
            return decodeGigaCtc(FloatBuffer.wrap(scores))
        }
        assertEquals("мама я", decode(0, 13, 13, 1, 13, 1, 0, 0, 32, 33, 0))
        assertEquals("сс", decode(18, 18, 33, 18, 18))
        assertEquals("", decode(33, 33))
        assertThrows(IllegalArgumentException::class.java) { decodeGigaCtc(FloatBuffer.allocate(35)) }
    }
}
