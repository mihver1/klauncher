package dev.klauncher.catalog

import org.junit.Assert.*
import org.junit.Test

class LibrarySearchTest {
    @Test fun renamedWorkAppMatchesTheOriginalAndEachAliasWithoutMergingSpellings() {
        val app = LaunchApp("work:12:maps/maps.Main", WORK_BADGE + "Путь", "maps",
            originalLabel = "Navigator", aliases = listOf("Маршрут", "Домой"))
        assertTrue(app.isWork)
        for (term in listOf("Путь", "navigator", "маршрут", "marshrut", "vfhihen", "домой")) {
            assertEquals(term, listOf(app), AppSearch.find(listOf(app), term))
        }
        assertTrue(AppSearch.find(listOf(app), "рутдом").isEmpty())
    }

    @Test fun badgeDoesNotReduceMatchQualityAndFavoritesBreakTiesNotExactMatches() {
        val starred = LaunchApp("work:7:docs/docs.Main", WORK_BADGE + "Mail App", "docs",
            originalLabel = "Mail App", favorite = true)
        val other = LaunchApp("a/a.Main", "Mail A", "a")
        val exact = LaunchApp("z/z.Main", "Mail", "z")
        val source = listOf(other, exact, starred)
        assertEquals(listOf(exact, starred, other), AppSearch.find(source, "mail"))
        assertEquals(source, AppSearch.find(source, ""))
        assertFalse(other.isWork)
    }

    @Test fun workIdsRequireACanonicalDeviceSerial() {
        assertEquals(42L, workSerial("work:42:pkg/pkg.Main"))
        assertEquals(0L, workSerial("work:0:pkg/pkg.Main"))
        for (value in listOf("-1", "", "012", "+12", " 1", "9999999999999999999999")) {
            assertNull(value, workSerial("work:$value:pkg/pkg.Main"))
        }
        assertNull(workSerial("pkg/pkg.Main"))
    }
}
