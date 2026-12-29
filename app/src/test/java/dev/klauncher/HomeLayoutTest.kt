package dev.klauncher

import android.content.Context
import android.content.Intent
import android.os.BatteryManager
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HomeLayoutTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val prefs get() = app.getSharedPreferences("home_layout", Context.MODE_PRIVATE)
    private fun layout() = HomeLayout(app) { error("Hidden note must not load the shelf") }

    @Test fun navigationMovesTheSelectedBlockAndPersistsEvenHiddenRows() {
        val panel = layout()
        panel.open()
        val original = panel.blocks
        assertEquals(BuildConfig.WEATHER_ENABLED, HomeBlock.WEATHER in original)
        assertFalse(panel.enabled(HomeBlock.NOTE))
        assertNull(panel.preview)
        assertTrue(panel.enabled(HomeBlock.TASKS))
        assertTrue(panel.move(-1))
        assertEquals(HomeBlock.TASKS, panel.blocks[panel.cursor])
        panel.key(' ')
        panel.key('U')
        assertEquals(HomeBlock.TASKS, panel.blocks[panel.cursor])
        assertEquals(HomeBlock.MEDIA, panel.blocks.last())
        val restored = layout()
        assertEquals(panel.blocks, restored.blocks)
        assertFalse(restored.enabled(HomeBlock.TASKS))
        restored.key('D')
        restored.key('R')
        assertEquals(original, layout().blocks)
        assertTrue(layout().enabled(HomeBlock.TASKS))
        assertEquals(0, restored.cursor)
        assertFalse(restored.key('X'))
    }

    @Test fun tasksAppendToTheSavedOrderAndResetOnlyInTheSelectedProfile() {
        val saved = "HUB,ALARM,WEATHER,CALENDAR,STATUS,MEDIA,NOTE,TOOLS"
        prefs.edit().putString("order", saved).putString("hidden", "MEDIA").apply()
        val home = layout()
        val previous = saved.split(',').map { HomeBlock.valueOf(it) }.filter { it.available }
        assertEquals(previous + HomeBlock.TASKS, home.blocks)
        assertFalse(home.enabled(HomeBlock.MEDIA))
        assertTrue(home.enabled(HomeBlock.TASKS))
        home.choose(home.blocks.lastIndex)

        fun car() = HomeLayout(app, LauncherProfile.CAR) { emptyList() }
        val other = car()
        assertEquals(home.blocks, other.blocks)
        assertFalse(other.enabled(HomeBlock.TASKS))
        other.key('R')
        assertTrue(car().enabled(HomeBlock.TASKS))
        assertEquals(HomeBlock.entries.filter { it.available }, car().blocks)
        assertFalse(layout().enabled(HomeBlock.TASKS))
        assertEquals(home.blocks, layout().blocks)
    }

    @Test fun staleAndRepeatedKeysCannotDuplicateBlocksOrOptInToNotes() {
        prefs.edit().putString("order", "HUB,HUB,unknown,STATUS").putInt("note", 1).apply()
        val panel = layout()
        assertEquals(listOf(HomeBlock.HUB, HomeBlock.STATUS), panel.blocks.take(2))
        assertEquals(HomeBlock.entries.filter { it.available }, panel.blocks.sortedBy { it.ordinal })
        assertNull(panel.preview)
    }

    @Test fun previewRequiresAnExplicitPinAndNeverFallsBackToAnotherNote() {
        val first = SavedText("a", "Личное", pinned = true)
        val second = SavedText("b", "Другая запись", pinned = true)
        var notes = listOf(first, SavedText("c", "Не закреплена"), second)
        fun open() = HomeLayout(app) { notes }
        val panel = open()
        panel.key('P')
        assertEquals(listOf(first, second), panel.choices)
        assertNull(panel.preview)
        panel.key('J')
        panel.enter()
        assertFalse(panel.picking)
        assertEquals(second, open().preview)
        assertEquals(second.id, prefs.all["note"])
        assertFalse(prefs.all.values.contains(second.text))
        notes = listOf(second.copy(text = "Новая версия"), first)
        assertEquals("Новая версия", panel.preview?.text)
        notes = listOf(first, second.copy(pinned = false))
        assertNull(panel.preview)
        notes = listOf(first)
        assertNull(open().preview)
        panel.enter() // still on the note row: switching off forgets the selection
        assertNull(layout().preview)
        panel.key('P')
        panel.enter()
        assertEquals(first, open().preview)
        panel.key('R')
        assertNull(layout().preview)
    }

    @Test fun batteryHandlesUnscaledValuesAndUnknownState() {
        assertEquals("Батарея —", homeBattery(null))
        val battery = Intent(Intent.ACTION_BATTERY_CHANGED).putExtra(BatteryManager.EXTRA_LEVEL, 2)
            .putExtra(BatteryManager.EXTRA_SCALE, 3)
        assertEquals("Батарея · 67%", homeBattery(battery))
        battery.putExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_CHARGING)
        assertEquals("Зарядка · 67%", homeBattery(battery))
        assertEquals("Батарея —", homeBattery(battery.putExtra(BatteryManager.EXTRA_SCALE, 0)))
    }

    @Test fun progressBelongsToTheHalfOpenIntervalOfATimedMeeting() {
        val meeting = Meeting(1, 100, "Встреча", false, 200, 1)
        assertNull(meeting.homeProgress(99))
        assertEquals(0f, meeting.homeProgress(100))
        assertEquals(.5f, meeting.homeProgress(150))
        assertNull(meeting.homeProgress(200))
        assertNull(meeting.copy(allDay = true).homeProgress(150))
        assertNull(meeting.copy(end = 100).homeProgress(100))
    }
}
