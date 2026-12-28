package dev.klauncher

import android.content.Context
import dev.klauncher.catalog.AppSearch
import dev.klauncher.catalog.LaunchApp
import dev.klauncher.catalog.WORK_BADGE
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LibraryStoreTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val personal = LaunchApp("maps/maps.Main", "Maps", "maps")
    private val work = LaunchApp("work:8:maps/maps.Main", WORK_BADGE + "Maps", "maps", originalLabel = "Maps")

    @Test fun organizerMetadataIsLocalToTheFullProfileAndComponentId() {
        val store = LibraryStore(app)
        val aliases = libraryAliases("  ДОМОЙ; домой, путь ,, Маршрут ")
        assertEquals(listOf("ДОМОЙ", "путь", "Маршрут"), aliases)
        val saved = LibraryItem(favorite = true, name = "Я еду", aliases = aliases, folder = "Город")
        assertNull(store.save(work.id, saved))
        val restored = LibraryStore(app)
        val rows = restored.visible(listOf(personal, work))
        assertEquals(listOf(work.id, personal.id), rows.map { it.id })
        assertEquals(WORK_BADGE + "Я еду", rows.first().label)
        assertEquals(personal, rows.last())
        assertEquals(saved, restored.item(work.id))
        assertEquals(rows, AppSearch.find(rows, "Maps"))
        assertEquals(listOf(rows.first()), AppSearch.find(rows, "marshrut"))
        assertNull(restored.save(work.id, saved.copy(hidden = true)))
        assertEquals(listOf(personal), LibraryStore(app).visible(listOf(personal, work)))
        assertTrue(AppSearch.find(restored.visible(listOf(personal, work)), "Маршрут").isEmpty())
        assertNull(restored.save(work.id, LibraryItem()))
        assertEquals(listOf(personal, work), LibraryStore(app).visible(listOf(work, personal)))
    }

    @Test fun recentsContainOnlyDistinctExplicitLaunchesFromTheLiveCatalog() {
        val rows = List(RECENT_LIMIT + 2) { LaunchApp("pkg/pkg.Main$it", "App $it", "pkg") }
        val store = LibraryStore(app)
        assertTrue(store.recentApps(store.visible(rows)).isEmpty())
        rows.forEach(store::launched)
        store.launched(rows[5])
        store.launched(rows[5])
        val recent = LibraryStore(app).recentApps(rows)
        assertEquals((listOf(rows[5]) + (rows.asReversed() - rows[5])).take(RECENT_LIMIT), recent)
        assertEquals(listOf(rows[5]), store.recentApps(listOf(rows[5])))
        assertNull(store.save(rows[5].id, LibraryItem(hidden = true)))
        store.launched(rows[5])
        assertNull(store.save(rows[5].id, LibraryItem(favorite = true)))
        val restored = LibraryStore(app)
        assertEquals(recent - rows[5], restored.recentApps(rows))
        restored.clearRecents()
        assertFalse(LibraryStore(app).hasRecent)
        assertTrue(LibraryStore(app).item(rows[5].id).favorite)
    }

    @Test fun disappearingProfileDoesNotSubstituteItsPersonalTwin() {
        val store = LibraryStore(app)
        store.launched(work)
        assertTrue(store.recentApps(listOf(personal)).isEmpty())
        assertEquals(listOf(work), store.recentApps(listOf(work, personal)))
        store.launched(personal)
        assertEquals(listOf(personal, work), store.recentApps(listOf(work, personal)))
    }

    @Test fun invalidEditsAndUnrelatedCorruptRowsDoNotReplaceGoodMetadata() {
        val store = LibraryStore(app)
        val item = LibraryItem(name = "Новое имя")
        assertNull(store.save(personal.id, item))
        for (bad in listOf(item.copy(name = "a".repeat(NAME_LIMIT + 1)), item.copy(name = "a\nb"),
            item.copy(folder = "\u202eскрыто"), item.copy(aliases = List(9) { "Alias$it" }))) {
            assertNotNull(store.save(personal.id, bad))
        }
        app.getSharedPreferences("local_library", Context.MODE_PRIVATE).edit()
            .putString("entry:${work.id}", "{").putInt("recents", 3).apply()
        val restored = LibraryStore(app)
        assertEquals(item, restored.item(personal.id))
        assertEquals(LibraryItem(), restored.item(work.id))
        assertFalse(restored.hasRecent)
    }
}
