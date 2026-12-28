package dev.klauncher.weather

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import javax.net.ssl.HttpsURLConnection
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject

object OpenMeteo {
    private val client = OpenMeteoClient()

    suspend fun cities(query: String): List<City> = withContext(Dispatchers.IO) {
        client.cities(query)
    }

    suspend fun current(city: City): Conditions = withContext(Dispatchers.IO) {
        client.current(city)
    }
}

internal class OpenMeteoClient(
    private val open: (URL) -> HttpURLConnection = { it.openConnection() as HttpsURLConnection },
) {
    fun cities(query: String): List<City> {
        val name = query.trim()
        if (name.isEmpty()) return emptyList()
        val encoded = URLEncoder.encode(name, Charsets.UTF_8.name())
        val response = get(
            "https://geocoding-api.open-meteo.com/v1/search?name=$encoded&count=5&language=ru",
        )
        // Open-Meteo omits results entirely for searches without matches.
        if (!response.has("results") && response.opt("generationtime_ms") is Number) return emptyList()
        val results = response.getJSONArray("results")
        return List(results.length()) { index ->
            val item = results.getJSONObject(index)
            val city = City(
                name = item.text("name"),
                region = item.text("admin1").ifEmpty { item.text("admin2") },
                country = item.text("country").ifEmpty { item.text("country_code") },
                latitude = item.number("latitude"),
                longitude = item.number("longitude"),
            )
            if (!city.isValid) throw JSONException("Invalid city")
            city
        }
    }

    fun current(city: City): Conditions {
        require(city.isValid)
        val response = get(
            "https://api.open-meteo.com/v1/forecast?latitude=${city.latitude}&longitude=${city.longitude}" +
                "&current=temperature_2m,weather_code,is_day&temperature_unit=celsius",
        )
        val current = response.getJSONObject("current")
        return Conditions(
            temperature = current.number("temperature_2m").roundToInt(),
            code = current.integer("weather_code", 0..99),
            isDay = current.integer("is_day", 0..1) == 1,
            fetchedAt = System.currentTimeMillis(),
        )
    }

    private fun JSONObject.text(key: String): String = (opt(key) as? String)?.trim().orEmpty()

    private fun JSONObject.number(key: String): Double = (opt(key) as? Number)?.toDouble()
        ?.takeIf { it.isFinite() } ?: throw JSONException("Invalid $key")

    private fun JSONObject.integer(key: String, range: IntRange): Int {
        val value = number(key)
        if (value % 1.0 != 0.0 || value.toInt() !in range) throw JSONException("Invalid $key")
        return value.toInt()
    }

    private fun get(url: String): JSONObject {
        val connection = open(URL(url))
        try {
            connection.requestMethod = "GET"
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 5_000
            connection.readTimeout = 7_000
            connection.setRequestProperty("User-Agent", "KLauncher")
            val status = connection.responseCode
            if (status !in 200..299) {
                connection.errorStream?.close()
                throw IOException("Open-Meteo HTTP $status")
            }
            val body = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val response = JSONObject(body)
            if (response.optBoolean("error")) throw JSONException("Open-Meteo error response")
            return response
        } finally {
            connection.disconnect()
        }
    }
}
