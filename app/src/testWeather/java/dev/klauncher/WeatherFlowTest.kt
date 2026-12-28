package dev.klauncher

import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.lifecycleScope
import dev.klauncher.weather.City
import dev.klauncher.weather.Conditions
import dev.klauncher.weather.WeatherStore
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "ru-rRU-w360dp-h400dp-port-xxhdpi")
class WeatherFlowTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun twoMatchingCitiesRequireExplicitSelectionBeforeTheFirstForecast() {
        val activity = compose.activity
        val selected = City("Киров", "Калужская область", "Россия", 54.08, 34.3)
        val first = selected.copy(region = "Кировская область", latitude = 58.6)
        val queries = mutableListOf<String>()
        val forecasts = mutableListOf<City>()
        val ui = compose.runOnIdle {
            val weather = WeatherState(activity, activity.lifecycleScope, findCities = {
                queries += it
                listOf(first, selected)
            }, fetch = {
                forecasts += it
                Conditions(11, 61, true, System.currentTimeMillis())
            })
            Launcher(activity, weather).also { launcher ->
                activity.setContent { LauncherScreen(launcher) }
            }
        }
        compose.onNodeWithText("Погода").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("Киров")
        assertEquals(emptyList<String>(), queries)
        compose.onNode(hasSetTextAction()).performImeAction()
        compose.onNodeWithText("Кировская область · Россия").assertIsDisplayed()
        assertEquals(listOf("Киров"), queries)
        assertEquals(emptyList<City>(), forecasts)
        assertEquals(null, WeatherStore(activity).city())
        compose.onNodeWithText("Калужская область · Россия").performClick()
        compose.onNodeWithText("Дождь", substring = true).assertIsDisplayed()
        assertEquals(listOf(selected), forecasts)
        assertEquals(selected, WeatherStore(activity).city())
        compose.onNodeWithText("Назад").performClick()
        compose.onNodeWithText("11°").assertIsDisplayed()
        assertEquals(Page.HOME, ui.page)
    }
}
