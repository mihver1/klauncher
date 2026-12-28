package dev.klauncher.weather

import android.content.Context
import androidx.core.content.edit

data class City(
    val name: String,
    val region: String,
    val country: String,
    val latitude: Double,
    val longitude: Double,
) {
    internal val isValid: Boolean
        get() = name.isNotBlank() && latitude in -90.0..90.0 && longitude in -180.0..180.0
}

data class Conditions(
    val temperature: Int,
    val code: Int,
    val isDay: Boolean,
    val fetchedAt: Long,
)

class WeatherStore(context: Context) {
    private val prefs = context.getSharedPreferences("weather", Context.MODE_PRIVATE)

    fun city(): City? = prefs.all.readCity()

    fun cached(): Conditions? {
        val values = prefs.all
        values.readCity() ?: return null
        return Conditions(
            temperature = values["temperature"] as? Int ?: return null,
            code = values["code"] as? Int ?: return null,
            isDay = values["isDay"] as? Boolean ?: return null,
            fetchedAt = values["fetchedAt"] as? Long ?: return null,
        )
    }

    fun saveCity(city: City?) {
        synchronized(writeLock) {
            if (city != null && city == this.city()) return
            prefs.edit {
                clear()
                if (city != null) {
                    require(city.isValid)
                    putString("name", city.name)
                    putString("region", city.region)
                    putString("country", city.country)
                    putLong("latitude", city.latitude.toBits())
                    putLong("longitude", city.longitude.toBits())
                }
            }
        }
    }

    fun saveConditions(city: City, data: Conditions) {
        synchronized(writeLock) {
            if (city != this.city()) return
            prefs.edit {
                putInt("temperature", data.temperature)
                putInt("code", data.code)
                putBoolean("isDay", data.isDay)
                putLong("fetchedAt", data.fetchedAt)
            }
        }
    }

    private fun Map<String, *>.readCity(): City? {
        return City(
            name = this["name"] as? String ?: return null,
            region = this["region"] as? String ?: return null,
            country = this["country"] as? String ?: return null,
            latitude = Double.fromBits(this["latitude"] as? Long ?: return null),
            longitude = Double.fromBits(this["longitude"] as? Long ?: return null),
        ).takeIf { it.isValid }
    }

    private companion object {
        // Serialize the check and write even if a late response uses a different store instance.
        val writeLock = Any()
    }
}
