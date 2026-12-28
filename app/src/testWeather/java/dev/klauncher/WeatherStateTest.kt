package dev.klauncher

import dev.klauncher.weather.City
import dev.klauncher.weather.Conditions
import dev.klauncher.weather.WeatherStore
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WeatherStateTest {
    private val context = RuntimeEnvironment.getApplication()
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val store = WeatherStore(context)
    private val city = City("Казань", "Татарстан", "Россия", 55.8, 49.1)
    private val other = city.copy(name = "Париж", latitude = 48.85, longitude = 2.35)
    private var now = 1_700_000_000_000L
    private fun data(n: Int) = Conditions(n, 0, true, now)

    @Test fun noRequestsBeforeConfirmationAndNoLocationBeforeSelection() {
        val sent = mutableListOf<String>()
        val weather = WeatherState(context, scope, { sent += it; listOf(city) },
            { sent += it.name; data(12) }, { now })
        weather.refresh(force = true)
        weather.edit("К")
        weather.search()
        assertTrue(weather.feedback.isNotEmpty())
        weather.edit("  Каз  ")
        assertTrue(sent.isEmpty())
        weather.search()
        assertEquals(listOf("Каз"), sent)
        assertNull(store.city())
        weather.select(weather.matches.single())
        assertEquals(listOf("Каз", "Казань"), sent)
        assertEquals(city, store.city())
        assertEquals(data(12), weather.display)
        assertEquals("", weather.query)
        weather.select(null)
        weather.refresh()
        assertNull(weather.display)
        assertNull(store.city())
        assertNull(store.cached())
        assertEquals(2, sent.size)
    }

    @Test fun cacheThrottlesRefreshAndFailedRequestsKeepRecentDataOnly() {
        var calls = 0
        val reading = data(-5)
        store.saveCity(city)
        store.saveConditions(city, reading)
        val weather = WeatherState(context, scope, fetch = {
            calls++
            if (calls < 4) throw IOException()
            data(7)
        }, clock = { now })
        now += 29 * 60_000
        weather.refresh()
        assertEquals(0, calls)
        now += 60_000
        weather.refresh()
        assertEquals(1, calls)
        assertTrue(weather.unavailable)
        assertEquals(reading, weather.display)
        assertFalse(weather.stale)
        now += 9 * 60_000
        weather.refresh()
        assertEquals(1, calls)
        weather.refresh(force = true)
        assertEquals(2, calls)
        now += 21 * 60_000
        weather.refresh()
        assertEquals(3, calls)
        assertTrue(weather.stale)
        now += 23 * 60 * 60_000
        assertNull(weather.display)
        weather.refresh()
        assertFalse(weather.unavailable)
        assertEquals(data(7), store.cached())
        assertEquals(data(7), weather.display)
    }

    @Test fun editingOrChangingCityCannotPublishCancelledResults() {
        val lookup = CompletableDeferred<List<City>>()
        val request = CompletableDeferred<Conditions>()
        var calls = 0
        val weather = WeatherState(context, scope, { withContext(NonCancellable) { lookup.await() } }, {
            calls++
            if (it == city) withContext(NonCancellable) { request.await() } else data(6)
        }, { now })
        weather.edit("Казань")
        weather.search()
        assertTrue(weather.searching)
        weather.edit("Париж")
        lookup.complete(listOf(city))
        assertTrue(weather.matches.isEmpty())
        assertFalse(weather.searching)
        weather.select(city)
        weather.refresh(force = true)
        assertEquals(1, calls)
        weather.select(other)
        request.complete(data(-7))
        assertEquals(data(6), weather.display)
        assertEquals(other, store.city())
        assertEquals(data(6), store.cached())
        assertFalse(weather.refreshing)
    }

    @Test fun failedSearchAndEmptyResultsCanBeRetriedWithoutSavingQueries() {
        var calls = 0
        val weather = WeatherState(context, scope, {
            when (++calls) {
                1 -> throw IOException()
                2 -> emptyList()
                else -> listOf(city)
            }
        })
        weather.edit("Казань")
        weather.search()
        assertFalse(weather.searching)
        assertTrue(weather.feedback.contains("соединение"))
        weather.search()
        assertTrue(weather.feedback.contains("не найден"))
        weather.search()
        assertEquals(listOf(city), weather.matches)
        assertEquals("", weather.feedback)
        assertNull(store.city())
    }
}
