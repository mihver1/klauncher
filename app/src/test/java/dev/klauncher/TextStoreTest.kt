package dev.klauncher

import android.content.Context
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TextStoreTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Test fun separateCollectionsPreserveExactTextAndSearchAcrossLinesAfterReload() {
        val text = "  Ёлка & <снег>\r\nВстреча\t☃  "
        val notes = TextStore(app, ToolKind.NOTE)
        val clips = TextStore(app, ToolKind.CLIP)
        assertNull(notes.save(SavedText("same", text, true)))
        assertNull(clips.save(SavedText("same", "Шаблон")))
        val restored = TextStore(app, ToolKind.NOTE)
        val item = restored.matches(" ВСТРЕЧА  елк ").single()
        assertEquals(text, item.text)
        assertTrue(item.pinned)
        assertTrue(restored.matches("Ёлка Шаблон").isEmpty())
        assertTrue(clips.matches("снег").isEmpty())
        restored.remove(item)
        assertTrue(TextStore(app, ToolKind.NOTE).matches("").isEmpty())
        assertEquals("Шаблон", TextStore(app, ToolKind.CLIP).matches("").single().text)
    }

    @Test fun pinnedThenMostRecentlyEditedWithStableIds() {
        val store = TextStore(app, ToolKind.NOTE)
        val a = SavedText("a", "первая")
        val b = SavedText("b", "вторая")
        val c = SavedText("c", "третья")
        fun order() = store.matches("").map { it.id }
        listOf(a, b, c).forEach { assertNull(store.save(it)) }
        assertEquals(listOf("c", "b", "a"), order())
        assertNull(store.save(a.copy(pinned = true)))
        assertEquals(listOf("a", "c", "b"), order())
        assertNull(store.save(b.copy(text = "изменено")))
        assertEquals(listOf("a", "b", "c"), order())
        assertNull(store.save(a))
        assertEquals(listOf("b", "c", "a"), order())
        assertEquals(store.matches(""), TextStore(app, ToolKind.NOTE).matches(""))
    }

    @Test fun invalidOrExcessRecordsNeverTruncateOrEvictGoodText() {
        val store = TextStore(app, ToolKind.CLIP)
        val full = SavedText("first", "Я".repeat(SAVED_TEXT_LIMIT))
        assertNull(store.save(full))
        for (invalid in listOf(" \n\t", full.text + "x", "неполный \uD800")) {
            assertNotNull(store.save(full.copy(text = invalid)))
        }
        assertEquals(full.text, TextStore(app, ToolKind.CLIP).matches("").single().text)
        repeat(SHELF_CAPACITY - 1) { assertNull(store.save(SavedText("id$it", "текст $it"))) }
        assertNotNull(store.save(SavedText("extra", "лишний")))
        assertEquals(full.text, store.matches("").last().text)
        assertNull(store.save(full.copy(text = "правки")))
        assertEquals(SHELF_CAPACITY, TextStore(app, ToolKind.CLIP).matches("").size)
    }

    @Test fun damagedRecordsDoNotHideValidOnes() {
        val store = TextStore(app, ToolKind.NOTE)
        assertNull(store.save(SavedText("valid", "Сохранено")))
        app.getSharedPreferences("local_notes", Context.MODE_PRIVATE).edit()
            .putString("bad", "{").putInt("other", 17).putString("missing", "{}").apply()
        assertEquals(store.matches(""), TextStore(app, ToolKind.NOTE).matches(""))
    }
}
