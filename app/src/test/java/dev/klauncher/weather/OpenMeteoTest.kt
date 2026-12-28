package dev.klauncher.weather

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OpenMeteoTest {
    private val city = City("Métro", "Region", "Country", 12.75, -20.5)
    private lateinit var connection: FakeConnection

    private fun client(body: String, status: Int = 200) = OpenMeteoClient { url ->
        FakeConnection(url, body, status).also { connection = it }
    }

    @Test
    fun searchEscapesUnicodeAndKeepsRegionsAndCountries() {
        val cities = client(
            """{"results":[
                {"name":"Métro","admin1":"Region","country":"Country","latitude":12.75,"longitude":-20.5},
                {"name":"Métro","admin1":null,"admin2":"Zone","country_code":"XX","latitude":0,"longitude":1}
            ]}""",
        ).cities("  é &x=#+?  ")

        assertEquals(listOf(city, City("Métro", "Zone", "XX", 0.0, 1.0)), cities)
        assertEquals(
            "https://geocoding-api.open-meteo.com/v1/search?name=%C3%A9+%26x%3D%23%2B%3F&count=5&language=ru",
            connection.url.toString(),
        )
        assertEquals("GET", connection.requestMethod)
        assertFalse(connection.useCaches)
        assertTrue(connection.connectTimeout in 1..10_000)
        assertTrue(connection.readTimeout in 1..10_000)
        assertTrue(connection.closed && connection.disconnected)
    }

    @Test
    fun blankSearchAndInvalidCoordinatesDoNotMakeRequests() {
        val offline = OpenMeteoClient { error("Unexpected request") }
        assertTrue(offline.cities("   ").isEmpty())
        assertThrows(IllegalArgumentException::class.java) { offline.current(city.copy(latitude = Double.NaN)) }
        assertThrows(IllegalArgumentException::class.java) { offline.current(city.copy(longitude = 181.0)) }
    }

    @Test
    fun validEmptyResultsAreDistinctFromGeocodingErrors() {
        assertTrue(client("""{"generationtime_ms":0.1}""").cities("Test").isEmpty())
        assertTrue(client("""{"results":[]}""").cities("Test").isEmpty())
        listOf(
            """{"error":true,"generationtime_ms":0.1}""",
            """{"results":null}""",
            """{"results":[{"name":null,"latitude":1,"longitude":2}]}""",
            """{"results":[{"name":"Test","latitude":91,"longitude":0}]}""",
        ).forEach { body ->
            assertThrows(JSONException::class.java) { client(body).cities("Test") }
        }
    }

    @Test
    fun forecastSendsOnlyCoordinatesAndUsesLocalFetchTime() {
        val start = System.currentTimeMillis()
        val data = client(
            """{"current":{"time":"2000-01-01T12:00","temperature_2m":-4.8,"weather_code":61,"is_day":0}}""",
        ).current(city)
        assertTrue(data.fetchedAt in start..System.currentTimeMillis())
        assertEquals(Conditions(-5, 61, false, data.fetchedAt), data)
        assertEquals(
            "https://api.open-meteo.com/v1/forecast?latitude=12.75&longitude=-20.5" +
                "&current=temperature_2m,weather_code,is_day&temperature_unit=celsius",
            connection.url.toString(),
        )
        val sunny = client("""{"current":{"temperature_2m":3.6,"weather_code":0,"is_day":1}}""").current(city)
        assertEquals(4, sunny.temperature)
        assertTrue(sunny.isDay)
    }

    @Test
    fun malformedForecastsNeverTurnIntoDefaults() {
        listOf(
            "invalid",
            """{"current":{}}""",
            """{"current":{"temperature_2m":null,"weather_code":0,"is_day":1}}""",
            """{"current":{"temperature_2m":8,"weather_code":1.5,"is_day":1}}""",
            """{"current":{"temperature_2m":8,"weather_code":0,"is_day":2}}""",
        ).forEach { body ->
            assertThrows(JSONException::class.java) { client(body).current(city) }
            assertTrue(connection.closed && connection.disconnected)
        }
    }

    @Test
    fun redirectsAndHttpErrorsAreNotFollowedOrParsed() {
        for (status in listOf(302, 429, 503)) {
            assertThrows(IOException::class.java) { client("invalid", status).cities("Test") }
            assertFalse(connection.instanceFollowRedirects)
            assertTrue(connection.closed && connection.disconnected)
        }
    }

    private class FakeConnection(url: URL, body: String, private val status: Int) : HttpURLConnection(url) {
        var disconnected = false
        var closed = false
        private val stream = object : ByteArrayInputStream(body.toByteArray()) {
            override fun close() {
                closed = true
                super.close()
            }
        }

        override fun connect() = Unit
        override fun disconnect() { disconnected = true }
        override fun usingProxy(): Boolean = false
        override fun getResponseCode(): Int = status
        override fun getInputStream(): InputStream = stream
        override fun getErrorStream(): InputStream = stream
    }
}
