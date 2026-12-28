package dev.klauncher

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.klauncher.weather.City
import dev.klauncher.weather.Conditions
import dev.klauncher.weather.OpenMeteo
import dev.klauncher.weather.WeatherStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

private const val MINUTE = 60_000L

/** No device location or search-as-you-type. Only the confirmed city is persisted. */
internal class WeatherState(
    context: Context,
    private val scope: CoroutineScope,
    private val findCities: suspend (String) -> List<City> = OpenMeteo::cities,
    private val fetch: suspend (City) -> Conditions = OpenMeteo::current,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val store = WeatherStore(context)
    private var lookup: Job? = null
    private var forecast: Job? = null
    private var failedAt: Long? = null
    var city by mutableStateOf(if (BuildConfig.WEATHER_ENABLED) store.city() else null); private set
    var conditions by mutableStateOf(if (city == null) null else store.cached()); private set
    var refreshing by mutableStateOf(false); private set
    var unavailable by mutableStateOf(false); private set
    var query by mutableStateOf(""); private set
    var matches by mutableStateOf(emptyList<City>()); private set
    var searching by mutableStateOf(false); private set
    var feedback by mutableStateOf(""); private set

    // Re-evaluate on each visible minute, including after clock corrections.
    val display get() = conditions?.takeIf { clock() - it.fetchedAt in 0 until 24 * 60 * MINUTE }
    val stale get() = display?.let { clock() - it.fetchedAt >= 60 * MINUTE } == true

    fun edit(value: String) {
        lookup?.cancel()
        searching = false
        query = value.filterNot(Char::isISOControl).take(80)
        matches = emptyList()
        feedback = ""
    }

    fun search() {
        if (!BuildConfig.WEATHER_ENABLED || searching) return
        val term = query.trim()
        if (term.length < 2) {
            feedback = "Введи хотя бы две буквы"
            return
        }
        searching = true
        feedback = ""
        lookup = scope.launch {
            try {
                val results = findCities(term)
                ensureActive()
                matches = results
                if (results.isEmpty()) feedback = "Город не найден. Попробуй другое название."
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ensureActive()
                feedback = "Не удалось найти город. Проверь соединение и повтори."
            }
            searching = false
        }
    }

    fun select(value: City?) {
        if (!BuildConfig.WEATHER_ENABLED) return
        stop()
        edit("")
        store.saveCity(value)
        city = value
        conditions = store.cached()
        failedAt = null
        unavailable = false
        refresh()
    }

    /** Called by the existing STARTED lifecycle tick; no background worker or alarm. */
    fun refresh(force: Boolean = false) {
        val place = city ?: return
        if (refreshing) return
        val now = clock()
        if (!force) {
            if (conditions?.let { now - it.fetchedAt in 0 until 30 * MINUTE } == true) return
            if (failedAt?.let { now - it in 0 until 10 * MINUTE } == true) return
        }
        refreshing = true
        forecast = scope.launch {
            try {
                val data = fetch(place)
                ensureActive()
                store.saveConditions(place, data)
                conditions = data
                unavailable = false
                failedAt = null
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ensureActive()
                unavailable = true
                failedAt = clock()
            }
            refreshing = false
        }
    }

    fun stop() {
        forecast?.cancel()
        lookup?.cancel()
        refreshing = false
        searching = false
    }
}
