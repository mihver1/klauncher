package dev.klauncher.weather

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WeatherStoreTest {
    private val context = RuntimeEnvironment.getApplication()
    private val store = WeatherStore(context)
    private val city = City("Town", "Region", "Country", 12.3456789, -9.87654321)
    private val conditions = Conditions(0, 0, false, 1_700_000_000_000L)

    @Test
    fun sameSelectionPreservesExactCoordinatesAndConditionsAcrossInstances() {
        assertNull(store.city())
        assertNull(store.cached())
        store.saveCity(city)
        assertNull(store.cached())
        store.saveConditions(city, conditions)

        val restored = WeatherStore(context)
        assertEquals(city, restored.city())
        restored.saveCity(city.copy())
        assertEquals(conditions, restored.cached())
    }

    @Test
    fun switchingToASameNamedCityRejectsLateResponses() {
        val oldRequest = WeatherStore(context)
        store.saveCity(city)
        store.saveConditions(city, conditions)
        val other = city.copy(region = "Elsewhere", latitude = 42.0)
        store.saveCity(other)
        assertNull(store.cached())

        val newData = conditions.copy(temperature = 20)
        store.saveConditions(other, newData)
        oldRequest.saveConditions(city, conditions)
        assertEquals(other, store.city())
        assertEquals(newData, store.cached())
    }

    @Test
    fun removingCityErasesAllWeatherDataAndPreventsRepopulation() {
        store.saveConditions(city, conditions)
        assertNull(store.cached())
        store.saveCity(city)
        store.saveConditions(city, conditions)
        store.saveCity(null)
        store.saveConditions(city, conditions)

        assertNull(store.city())
        assertNull(store.cached())
        assertTrue(context.getSharedPreferences("weather", Context.MODE_PRIVATE).all.isEmpty())
    }

    @Test
    fun partialOrWronglyTypedRecordsAreTreatedAsMissing() {
        store.saveCity(city)
        store.saveConditions(city, conditions)
        val prefs = context.getSharedPreferences("weather", Context.MODE_PRIVATE)
        prefs.edit().remove("isDay").apply()
        assertNull(store.cached())
        assertEquals(city, store.city())
        store.saveConditions(city, conditions)
        prefs.edit().putString("latitude", "bad").apply()
        assertNull(store.city())
        assertNull(store.cached())
    }
}
