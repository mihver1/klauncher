package dev.klauncher

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.ResolveInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.provider.Settings
import android.text.InputType
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import dev.klauncher.catalog.AppCatalog
import dev.klauncher.hub.HubItem
import dev.klauncher.hub.HubListener
import dev.klauncher.hub.HubState
import dev.klauncher.hub.MediaLine
import dev.klauncher.tasks.LocalTask
import dev.klauncher.tasks.NextTurn
import dev.klauncher.tasks.QueueId
import dev.klauncher.tasks.TaskStatus
import dev.klauncher.weather.City
import dev.klauncher.weather.Conditions
import dev.klauncher.weather.WeatherStore
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "ru-rRU-w360dp-h400dp-port-xxhdpi")
class LauncherActivityTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private var calendarStub: CalendarStub? = null

    @After fun closeCalendar() {
        calendarStub?.shutdown()
    }

    private fun key(code: Int, duration: Long = 40, shift: Boolean = false) = compose.runOnIdle {
        val t = SystemClock.uptimeMillis()
        val flags = if (shift) KeyEvent.META_SHIFT_ON else 0
        compose.activity.dispatchKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0, flags))
        compose.activity.dispatchKeyEvent(KeyEvent(t, t + duration, KeyEvent.ACTION_UP, code, 0, flags))
    }

    private fun screen(name: String) {
        val bitmap = compose.runOnIdle {
            val view = compose.activity.window.decorView
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also {
                view.draw(Canvas(it))
            }
        }
        val directory = File("build/reports/screens/${BuildConfig.FLAVOR}").apply { mkdirs() }
        File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun editor(action: Int? = null): InputConnection = compose.runOnIdle {
        val view = checkNotNull(compose.activity.window.currentFocus)
        assertEquals(true, view.onCheckIsTextEditor())
        val info = EditorInfo()
        val connection = checkNotNull(view.onCreateInputConnection(info))
        assertEquals(InputType.TYPE_CLASS_TEXT, info.inputType and InputType.TYPE_MASK_CLASS)
        if (action != null) assertEquals(action, info.imeOptions and EditorInfo.IME_MASK_ACTION)
        connection
    }

    private fun scroll(amount: Float) = compose.runOnIdle {
        val time = SystemClock.uptimeMillis()
        val pointer = MotionEvent.PointerProperties().apply { id = 0 }
        val axes = MotionEvent.PointerCoords().apply { setAxisValue(MotionEvent.AXIS_VSCROLL, amount) }
        val event = MotionEvent.obtain(time, time, MotionEvent.ACTION_SCROLL, 1, arrayOf(pointer), arrayOf(axes),
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHPAD, 0)
        try {
            compose.activity.dispatchGenericMotionEvent(event)
        } finally {
            event.recycle()
        }
    }

    @Test fun imeTakesOverTheOpeningLetterAndCommitsRussianWordsOnce() {
        val activity = compose.activity
        val ui = activity.launcher
        key(KeyEvent.KEYCODE_G)
        val input = editor(EditorInfo.IME_ACTION_SEARCH)
        compose.runOnIdle {
            // Like a launcher-aware IME, take over just the prefix that opened search.
            assertEquals("g", input.getTextBeforeCursor(2, 0).toString())
            assertEquals("", input.getTextAfterCursor(1, 0).toString())
            assertEquals(true, input.deleteSurroundingText(1, 0))
        }
        compose.runOnIdle {
            assertEquals("", ui.query)
            input.setComposingText("при", 1)
        }
        compose.runOnIdle {
            assertEquals("при", ui.query)
            input.setComposingText("прив", 1)
        }
        compose.runOnIdle { input.commitText("привет", 1) }
        compose.runOnIdle {
            assertEquals("привет", ui.query)
            input.commitText(" мир", 1)
        }
        compose.runOnIdle {
            assertEquals("привет мир", ui.query)
            input.setSelection(7, 10)
        }
        compose.runOnIdle { input.commitText("Миша", 1) }
        compose.runOnIdle { assertEquals("привет Миша", ui.query) }
        key(KeyEvent.KEYCODE_SYM, 650)
        key(KeyEvent.KEYCODE_LANGUAGE_SWITCH)
        key(KeyEvent.KEYCODE_SWITCH_CHARSET)
        assertEquals("привет Миша", ui.query)
        assertEquals(Page.SEARCH, ui.page)
        assertEquals(null, shadowOf(activity).nextStartedActivity)
    }

    @Test fun swipeAndScrollHaveSeparateOwnersAndKeepQueryAndShortcuts() {
        val activity = compose.activity
        val ui = activity.launcher
        val ime = shadowOf(checkNotNull(activity.getSystemService(InputMethodManager::class.java)))
        installApps("example.t1" to "Тест А", "example.t2" to "Тест Б")
        compose.waitUntil(5000) { compose.waitForIdle(); ui.results.any { it.title == "Тест А" } }
        assertEquals(true, scroll(-1f))
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        assertEquals(false, ime.isSoftInputVisible)
        assertEquals(Page.SEARCH, ui.page)
        assertEquals(true, scroll(-1f))
        assertEquals(1, ui.cursor)
        compose.onNodeWithText("Поиск").performClick()
        val input = editor(EditorInfo.IME_ACTION_SEARCH)
        assertEquals(true, ime.isSoftInputVisible)
        compose.runOnIdle { input.commitText("тест", 1) }
        compose.waitForIdle()
        assertEquals(0, ui.cursor)
        assertEquals(true, scroll(-1f))
        compose.runOnIdle {
            val gesture = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)
            gesture.source = InputDevice.SOURCE_TOUCHPAD
            assertEquals(true, activity.dispatchKeyEvent(gesture))
            activity.dispatchKeyEvent(KeyEvent.changeAction(gesture, KeyEvent.ACTION_UP))
        }
        assertEquals(0, ui.cursor)
        assertEquals("тест", ui.query)
        compose.onNodeWithText("К списку").performClick()
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        assertEquals(false, ime.isSoftInputVisible)
        assertEquals(true, scroll(-1f))
        assertEquals(1, ui.cursor)
        assertEquals("тест", ui.query)
        compose.onNodeWithText("тест").performClick()
        editor(EditorInfo.IME_ACTION_SEARCH)
        key(KeyEvent.KEYCODE_DPAD_UP)
        assertEquals(0, ui.cursor)
        assertEquals(false, ui.editingQuery)
        key(KeyEvent.KEYCODE_ESCAPE)
        key(KeyEvent.KEYCODE_ENTER)
        val empty = editor(EditorInfo.IME_ACTION_SEARCH)
        compose.runOnIdle { empty.commitText("тел", 1) }
        compose.runOnIdle { assertEquals("тел", ui.query) }
        key(KeyEvent.KEYCODE_TAB, shift = true)
        assertEquals(SearchTab.PEOPLE, ui.searchTab)
        assertEquals(false, ui.editingQuery)
        key(KeyEvent.KEYCODE_ESCAPE)
        assertEquals(true, scroll(1f))
        assertEquals(Page.HUB, ui.page)
    }

    @Test fun imeCommitsToACommandAndThenAMultilineNoteWithoutTriggeringActions() {
        val ui = compose.activity.launcher
        key(KeyEvent.KEYCODE_ENTER)
        val input = editor(EditorInfo.IME_ACTION_SEARCH)
        compose.runOnIdle { input.commitText("n ", 1) }
        compose.runOnIdle { input.commitText("Купить чай", 1) }
        compose.runOnIdle {
            assertEquals("n Купить чай", ui.query)
            assertEquals(0, ui.shelf.matches(ToolKind.NOTE, "").size)
            input.performEditorAction(EditorInfo.IME_ACTION_SEARCH)
        }
        compose.runOnIdle {
            assertEquals(Page.HOME, ui.page)
            assertEquals("Купить чай", ui.shelf.matches(ToolKind.NOTE, "").single().text)
            ui.openTool(ToolKind.NOTE)
        }
        key(KeyEvent.KEYCODE_N)
        val note = editor()
        compose.runOnIdle { note.commitText("ёжик\nв тумане", 1) }
        compose.runOnIdle { assertEquals("ёжик\nв тумане", ui.shelf.draft) }
        scroll(-1f)
        key(KeyEvent.KEYCODE_ENTER, shift = true)
        compose.runOnIdle { assertEquals("ёжик\nв тумане", ui.shelf.selected?.text) }
    }

    @Test fun fastRollsAndOverlappingKeysKeepThePhysicalOrder() {
        val activity = compose.activity
        compose.runOnIdle {
            val start = SystemClock.uptimeMillis()
            fun event(action: Int, code: Int, delta: Long) {
                activity.dispatchKeyEvent(KeyEvent(start, start + delta, action, code, 0))
            }
            event(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_T, 0)
            event(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_E, 40)
            event(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_T, 60)
            event(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_L, 80)
            event(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_L, 110)
            event(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_E, 130)
        }
        compose.onNodeWithText("tel").assertIsDisplayed()
        key(KeyEvent.KEYCODE_ESCAPE)
        key(KeyEvent.KEYCODE_ENTER)
        key(KeyEvent.KEYCODE_F, shift = true)
        assertEquals(SearchTab.APPS, activity.launcher.searchTab)
        key(KeyEvent.KEYCODE_F, shift = true)
        assertEquals(SearchTab.ACTIONS, activity.launcher.searchTab)
        key(KeyEvent.KEYCODE_ESCAPE)
        compose.runOnIdle {
            val down = SystemClock.uptimeMillis()
            activity.dispatchKeyEvent(KeyEvent(down, down, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SPACE, 0))
            assertEquals(Page.HUB, activity.launcher.page)
            activity.dispatchKeyEvent(KeyEvent(down, down + 451, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SPACE, 0))
            assertEquals(Page.HOME, activity.launcher.page)
        }
    }

    @Test fun hubPermissionShortcutsTargetOnlyOurAppAndListener() {
        val activity = compose.activity
        key(KeyEvent.KEYCODE_SPACE)
        compose.onNodeWithText("Android отказал в доступе?").assertIsDisplayed()
        key(KeyEvent.KEYCODE_I)
        val details = shadowOf(activity).nextStartedActivity
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, details.action)
        assertEquals("package:${activity.packageName}", details.dataString)
        key(KeyEvent.KEYCODE_ENTER)
        val listener = shadowOf(activity).nextStartedActivity
        assertEquals(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS, listener.action)
        assertEquals(ComponentName(activity, HubListener::class.java).flattenToString(),
            listener.getStringExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME))
        assertEquals(false, activity.launcher.hubAllowed)
    }

    @Test fun homeCommandIsSearchableAndReopensSystemSettings() {
        val activity = compose.activity
        key(KeyEvent.KEYCODE_H)
        key(KeyEvent.KEYCODE_O)
        key(KeyEvent.KEYCODE_M)
        key(KeyEvent.KEYCODE_E)
        compose.onNodeWithText(Command.DEFAULT_HOME.title).assertIsDisplayed()
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(Settings.ACTION_HOME_SETTINGS, shadowOf(activity).nextStartedActivity.action)
    }

    @Test fun dashboardPeekHubAndSearch() {
        compose.onNodeWithText("СЕГОДНЯ").assertIsDisplayed()
        screen("Dashboard")
        key(KeyEvent.KEYCODE_SPACE, 501)
        compose.onNodeWithText("СЕГОДНЯ").assertIsDisplayed()
        key(KeyEvent.KEYCODE_SPACE)
        compose.onNodeWithText("Подключить Hub").assertIsDisplayed()
        screen("Hub")
        key(KeyEvent.KEYCODE_SPACE)
        key(KeyEvent.KEYCODE_T)
        key(KeyEvent.KEYCODE_E)
        compose.onNodeWithText("te").assertIsDisplayed()
        screen("Search")
        key(KeyEvent.KEYCODE_DEL)
        compose.onNodeWithText("t").assertIsDisplayed()
        compose.onNodeWithText("Таймеры").assertIsDisplayed()
        screen("TimerShortcut")
        key(KeyEvent.KEYCODE_ESCAPE)
        key(KeyEvent.KEYCODE_ALT_LEFT)
        compose.onNodeWithText("Клавиши").assertIsDisplayed()
        key(KeyEvent.KEYCODE_M)
        compose.onNodeWithText("Удержание M").assertIsDisplayed()
    }

    @Test fun notificationListenerRoutesInlineReplyAndLosesDataWhenDisconnected() {
        val activity = compose.activity
        val app = activity.application
        val manager = activity.getSystemService(android.app.NotificationManager::class.java)!!
        val component = ComponentName(activity, HubListener::class.java)
        val controller = org.robolectric.Robolectric.buildService(HubListener::class.java).create()
        val listener = controller.get()
        val action = "dev.klauncher.TEST_REPLY"
        val target = PendingIntent.getBroadcast(app, 8, Intent(action).setPackage(app.packageName),
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val input = RemoteInput.Builder("reply").build()
        val reply = Notification.Action.Builder(null, "Ответить", target).addRemoteInput(input)
            .setSemanticAction(Notification.Action.SEMANTIC_ACTION_REPLY).build()
        val notice = Notification.Builder(app, "test").setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("Тестовый чат").setContentText("Как дела?")
            .setCategory(Notification.CATEGORY_MESSAGE).addAction(reply).build()
        try {
            compose.runOnIdle {
                shadowOf(manager).setNotificationListenerAccessGranted(component, true)
                shadowOf(listener).addActiveNotification(app.packageName, 77, notice)
                listener.onListenerConnected()
            }
            compose.waitUntil(5000) {
                compose.waitForIdle()
                activity.launcher.hub.items.isNotEmpty()
            }
            key(KeyEvent.KEYCODE_SPACE)
            compose.onNodeWithText("Тестовый чат").assertIsDisplayed()
            key(KeyEvent.KEYCODE_R)
            val replyInput = editor(EditorInfo.IME_ACTION_SEND)
            compose.runOnIdle { replyInput.commitText("Привет!", 1) }
            scroll(-1f)
            assertEquals("Привет!", activity.launcher.replyDraft)
            key(KeyEvent.KEYCODE_ENTER)
            val sent = shadowOf(app).broadcastIntents.single { it.action == action }
            assertEquals("Привет!", RemoteInput.getResultsFromIntent(sent).getString("reply"))
            assertEquals("", activity.launcher.replyDraft)
            key(KeyEvent.KEYCODE_D)
            assertEquals(0, listener.activeNotifications.size)
            compose.runOnIdle { listener.onListenerDisconnected() }
            compose.waitForIdle()
            assertEquals(HubState(), activity.launcher.hub)
        } finally {
            controller.destroy()
        }
    }

    private fun typeKeys(text: String) {
        text.forEach { ch ->
            if (ch == ' ') key(KeyEvent.KEYCODE_SPACE) else key(KeyEvent.KEYCODE_A + (ch - 'a'))
        }
    }

    @Test fun toolNoteCreationFilteringEditingAndDeletionUseExplicitKeys() {
        val activity = compose.activity
        val ui = activity.launcher
        typeKeys("n ")
        compose.runOnIdle { ui.changeQuery("n Купить молоко") }
        compose.onNodeWithText("Сохранить заметку").assertIsDisplayed()
        assertEquals(true, ui.shelf.matches(ToolKind.NOTE, "").isEmpty())
        assertEquals(false, ui.contacts.loading)
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(Page.HOME, ui.page)
        assertEquals("Купить молоко", ui.shelf.matches(ToolKind.NOTE, "").single().text)
        searchTool("n Купить хлеб")
        key(KeyEvent.KEYCODE_ENTER)
        searchTool("n молоко")
        compose.onNodeWithText("Купить молоко").assertIsDisplayed()
        compose.onNodeWithText("Купить хлеб").assertDoesNotExist()
        screen("NoteMatch")
        key(KeyEvent.KEYCODE_J, shift = true)
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(Page.SHELF, ui.page)
        assertEquals(true, ui.shelf.reading)
        key(KeyEvent.KEYCODE_P)
        assertEquals(true, ui.shelf.selected?.pinned)
        key(KeyEvent.KEYCODE_E)
        compose.onNodeWithContentDescription("Текст заметки").performTextReplacement("Список покупок\nМолоко и чай")
        screen("NoteEdit")
        key(KeyEvent.KEYCODE_ENTER, shift = true)
        assertEquals("Список покупок\nМолоко и чай", ui.shelf.selected?.text)
        key(KeyEvent.KEYCODE_C)
        val clipboard = checkNotNull(activity.getSystemService(android.content.ClipboardManager::class.java))
        assertEquals("Список покупок\nМолоко и чай", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
        typeKeys("n")
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(true, ui.shelf.rows.first().pinned)
        screen("Notes")
        key(KeyEvent.KEYCODE_ALT_LEFT)
        compose.onNodeWithText("Открепить").assertIsDisplayed()
        screen("NoteActions")
        key(KeyEvent.KEYCODE_D)
        key(KeyEvent.KEYCODE_ESCAPE)
        assertEquals(2, ui.shelf.rows.size)
        key(KeyEvent.KEYCODE_DEL)
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals("Купить хлеб", ui.shelf.rows.single().text)
        assertEquals(null, shadowOf(activity).nextStartedActivity)
    }

    @Test fun toolOversizeInputDoesNotExecuteStaleTextOrQueryContacts() {
        val activity = compose.activity
        val ui = activity.launcher
        compose.runOnIdle {
            shadowOf(activity.application).grantPermissions(android.Manifest.permission.READ_CONTACTS)
            ui.refreshPermissions()
            ui.search()
            ui.changeQuery("n приватная заметка")
            assertEquals(false, ui.contacts.loading)
            ui.changeQuery("n " + "я".repeat(511))
        }
        compose.onNodeWithText("Текст не вставлен").assertIsDisplayed()
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(Page.SEARCH, ui.page)
        assertEquals(emptyList<SavedText>(), ui.shelf.matches(ToolKind.NOTE, ""))
        compose.runOnIdle { ui.changeQuery("r 15m Личное дело") }
        assertEquals(false, ui.contacts.loading)
        assertEquals(1, ui.results.size)
        compose.runOnIdle { ui.changeSearchTab(SearchTab.APPS) }
        assertEquals(true, ui.results.none { it is Entry.Tool })
    }

    @Test fun toolClipCapturesOnlyOnVAndNeverAddsToNotes() {
        val activity = compose.activity
        val clip = checkNotNull(activity.getSystemService(android.content.ClipboardManager::class.java))
        fun copy(text: String) = clip.setPrimaryClip(android.content.ClipData.newPlainText("test", text))
        copy("Первый фрагмент")
        typeKeys("clip")
        val ui = activity.launcher
        key(KeyEvent.KEYCODE_ENTER)
        compose.onNodeWithText("Нет фрагментов").assertIsDisplayed()
        assertEquals(true, ui.shelf.rows.isEmpty())
        copy("Буду через 15 минут")
        key(KeyEvent.KEYCODE_V)
        assertEquals("Буду через 15 минут", ui.shelf.rows.single().text)
        key(KeyEvent.KEYCODE_P)
        key(KeyEvent.KEYCODE_V)
        assertEquals(true, ui.shelf.rows.single().pinned)
        screen("Clips")
        copy("Не добавлять")
        key(KeyEvent.KEYCODE_ESCAPE)
        searchTool("clip минут")
        compose.onNodeWithText("Буду через 15 минут").performClick()
        key(KeyEvent.KEYCODE_C)
        assertEquals("Буду через 15 минут", clip.primaryClip?.getItemAt(0)?.text?.toString())
        assertEquals(1, ui.shelf.matches(ToolKind.CLIP, "").size)
        assertEquals(0, ui.shelf.matches(ToolKind.NOTE, "").size)
        assertEquals(Page.HOME, ui.page)
    }

    @Test fun toolBackupCommandOpensOnlyTheRequestedSystemPicker() {
        val activity = compose.activity
        val ui = activity.launcher
        typeKeys("backup")
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(Page.BACKUP, ui.page)
        assertEquals(null, shadowOf(activity).nextStartedActivity)
        screen("Backup")
        key(KeyEvent.KEYCODE_E)
        val create = shadowOf(activity).nextStartedActivity
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, create.action)
        assertEquals("application/json", create.type)
        assertEquals(null, shadowOf(activity).lastRequestedPermission)
    }

    private fun alarmAccess(exact: Boolean = true, granted: Boolean = true) = compose.runOnIdle {
        val activity = compose.activity
        val permission = android.Manifest.permission.POST_NOTIFICATIONS
        val app = shadowOf(activity.application)
        if (granted) app.grantPermissions(permission) else app.denyPermissions(permission)
        val manager = checkNotNull(activity.getSystemService(android.app.NotificationManager::class.java))
        shadowOf(manager).setNotificationsEnabled(granted)
        org.robolectric.shadows.ShadowAlarmManager.setCanScheduleExactAlarms(exact)
    }

    @Test fun voiceSetupHasThreeEntrancesAndNeverRequestsAudioByItself() {
        val activity = compose.activity
        val ui = activity.launcher
        key(KeyEvent.KEYCODE_ENTER)
        editor(EditorInfo.IME_ACTION_SEARCH)
        compose.onNodeWithContentDescription("Голосовой ввод").performClick()
        compose.onNodeWithText("Выбрать файл").assertIsDisplayed()
        assertEquals(Page.VOICE, ui.page)
        assertEquals(null, shadowOf(activity).nextStartedActivity)
        screen("VoiceSetup")
        key(KeyEvent.KEYCODE_ESCAPE)
        assertEquals(Page.SEARCH, ui.page)
        key(KeyEvent.KEYCODE_ESCAPE)
        key(KeyEvent.KEYCODE_ENTER, 450)
        assertEquals(Page.VOICE, ui.page)
        key(KeyEvent.KEYCODE_ESCAPE)
        typeKeys("voice")
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(Page.VOICE, ui.page)
        assertEquals(VoiceStep.READY, ui.voice.step)
        assertEquals(null, shadowOf(activity).nextStartedActivity)
        key(KeyEvent.KEYCODE_ENTER)
        val browser = checkNotNull(shadowOf(activity).nextStartedActivity)
        assertEquals(Intent.ACTION_VIEW, browser.action)
        assertEquals(VoiceModel.DOWNLOAD, browser.dataString)
    }

    @Test fun voiceNotesAreEditableAndNeverGoToAConflictingAliasOrContacts() {
        val activity = compose.activity
        val ui = activity.launcher
        compose.runOnIdle {
            shadowOf(activity.application).grantPermissions(android.Manifest.permission.READ_CONTACTS)
            ui.refreshPermissions()
            ui.commands.edit(QuickRule("n", "Не отправлять", QuickRule.SHARE))
            checkNotNull(ui.commands.save())
            ui.showVoice()
            ui.previewSpeech("заметка купить молоко", 520)
        }
        assertEquals("n купить молоко", ui.query)
        assertEquals(false, ui.editingQuery)
        assertEquals(false, ui.contacts.loading)
        assertEquals(ToolKind.NOTE, (ui.results.single() as Entry.Tool).kind)
        assertEquals(emptyList<SavedText>(), ui.shelf.matches(ToolKind.NOTE, ""))
        compose.onNodeWithText("n купить молоко").performClick()
        editor(EditorInfo.IME_ACTION_SEARCH)
        compose.onNodeWithContentDescription("Запрос").performTextReplacement("n купить хлеб")
        assertEquals(false, ui.contacts.loading)
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals("купить хлеб", ui.shelf.matches(ToolKind.NOTE, "").single().text)
        assertEquals(Page.HOME, ui.page)
        assertEquals(false, ui.spoken)
        assertEquals(null, shadowOf(activity).nextStartedActivity)
        searchTool("n текст")
        assertEquals(QuickRule.SHARE, (ui.results.single() as Entry.Quick).invocation.rule.target)
    }

    @Test fun spokenTimersRemindersAndAmbiguousWordsWaitForTheUser() {
        val activity = compose.activity
        val ui = activity.launcher
        fun preview(text: String) = compose.runOnIdle {
            ui.showVoice()
            ui.previewSpeech(text, 520)
            assertEquals(Page.SEARCH, ui.page)
            assertEquals(null, ui.alarms.pending)
            assertEquals(null, shadowOf(activity).nextStartedActivity)
        }
        preview("поставь таймер на двадцать минут")
        compose.onNodeWithText("Через 20 мин").assertIsDisplayed()
        compose.onNodeWithText("520 мс", substring = true).assertIsDisplayed()
        screen("VoicePreview")
        preview("напомни завтра в девять купить хлеб")
        assertEquals("r завтра 09:00 купить хлеб", ui.query)
        assertEquals(ToolKind.REMINDER, (ui.results.single() as Entry.Tool).kind)
        preview("таймер на ноль минут")
        assertEquals(true, ui.results.none { it is Entry.Tool })
        preview("send личный текст")
        assertEquals(true, ui.results.none { it is Entry.Quick })
        preview("я".repeat(513))
        assertEquals(true, ui.results.isEmpty())
        assertEquals(true, ui.queryTooLong)
        key(KeyEvent.KEYCODE_ESCAPE)
        assertEquals(null, ui.speechMillis)
        assertEquals(true, ToolAlarms(activity).active().isEmpty())
    }

    @Test fun speechUsesAppAndPeopleTabsWithoutLaunchingOrDialing() {
        val activity = compose.activity
        val ui = activity.launcher
        installApps("example.telegram" to "Telegram")
        val provider = activity.application.installPhoneStub().apply { phone(107, "Мама", "+7 900 123-45-67") }
        compose.runOnIdle {
            shadowOf(activity.application).grantPermissions(android.Manifest.permission.READ_CONTACTS)
            ui.refreshPermissions()
            ui.showVoice()
            ui.previewSpeech("открой телеграм", 520)
        }
        assertEquals(SearchTab.APPS, ui.searchTab)
        compose.waitUntil(5000) { compose.waitForIdle(); ui.results.singleOrNull()?.title == "Telegram" }
        assertEquals(null, provider.uri)
        assertEquals(null, shadowOf(activity).nextStartedActivity)
        compose.runOnIdle {
            ui.showVoice()
            ui.previewSpeech("позвони маме", 520)
        }
        assertEquals(SearchTab.PEOPLE, ui.searchTab)
        compose.waitUntil(5000) { compose.waitForIdle(); ui.results.singleOrNull()?.title == "Мама" }
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(Page.PERSON, ui.page)
        assertEquals(null, shadowOf(activity).nextStartedActivity)
    }

    private fun searchTool(query: String) = compose.runOnIdle {
        compose.activity.launcher.apply { search(); changeQuery(query) }
    }

    @Test fun toolTimersShowLiveDeadlinesAndCancelOnlyTheChosenAlarmAfterRestart() {
        alarmAccess()
        val engine = ToolAlarms(compose.activity)
        val ui = searchTool("t 1h30m Фокус")
        compose.onNodeWithText("Через 1 ч 30 мин").assertIsDisplayed()
        assertEquals(true, engine.active().isEmpty())
        assertEquals(null, shadowOf(compose.activity).nextStartedActivity)
        screen("TimerPreview")
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(Page.ALARMS, ui.page)
        assertEquals("Фокус", engine.active().single().title)
        assertEquals(true, engine.active().single().timer)
        screen("Timer")
        key(KeyEvent.KEYCODE_N)
        assertEquals("t ", ui.query)
        compose.runOnIdle { ui.changeQuery("t 5m Чай") }
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(listOf("Чай", "Фокус"), engine.active().map { it.title })
        compose.activityRule.scenario.recreate()
        compose.waitForIdle()
        typeKeys("t")
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(2, compose.activity.launcher.alarms.items.size)
        screen("Timers")
        key(KeyEvent.KEYCODE_J)
        key(KeyEvent.KEYCODE_D)
        assertEquals("Фокус", compose.activity.launcher.alarms.confirming?.title)
        key(KeyEvent.KEYCODE_ESCAPE)
        assertEquals(2, engine.active().size)
        key(KeyEvent.KEYCODE_ENTER)
        compose.onNodeWithText("Остановить").performClick()
        assertEquals("Чай", engine.active().single().title)
    }

    @Test fun toolReminderShowsNextDateAndDoesNotConsumeIncompleteText() {
        alarmAccess()
        val engine = ToolAlarms(compose.activity)
        val ui = searchTool("r 25:99 Забрать заказ")
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(Page.SEARCH, ui.page)
        assertEquals(true, engine.active().isEmpty())
        compose.runOnIdle { ui.changeQuery("r завтра 10:00 Совещание") }
        compose.onNodeWithText("Завтра, 10:00").assertIsDisplayed()
        screen("ReminderPreview")
        key(KeyEvent.KEYCODE_ENTER)
        compose.onNodeWithText("Совещание").assertIsDisplayed()
        assertEquals(false, engine.active().single().timer)
        assertEquals("Совещание", engine.active().single().title)
        screen("Reminders")
        key(KeyEvent.KEYCODE_ESCAPE)
        typeKeys("r")
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(1, ui.alarms.items.size)
        key(KeyEvent.KEYCODE_ENTER)
        compose.onNodeWithText("Отменить сигнал").performClick()
        assertEquals(true, engine.active().isEmpty())
    }

    @Suppress("DEPRECATION")
    @Test fun toolRequestsNotificationPermissionOnlyForAValidConfirmedCommand() {
        alarmAccess(granted = false)
        val activity = compose.activity
        val engine = ToolAlarms(activity)
        typeKeys("r")
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(Page.ALARMS, activity.launcher.page)
        assertEquals(null, shadowOf(activity).lastRequestedPermission)
        key(KeyEvent.KEYCODE_N)
        compose.runOnIdle { activity.launcher.changeQuery("r 15m Позвонить клиенту") }
        assertEquals(null, shadowOf(activity).lastRequestedPermission)
        key(KeyEvent.KEYCODE_ENTER)
        val request = checkNotNull(shadowOf(activity).lastRequestedPermission)
        assertEquals(listOf(android.Manifest.permission.POST_NOTIFICATIONS), request.requestedPermissions.toList())
        assertEquals(true, engine.active().isEmpty())
        compose.runOnIdle {
            activity.onRequestPermissionsResult(request.requestCode, request.requestedPermissions,
                intArrayOf(android.content.pm.PackageManager.PERMISSION_DENIED))
        }
        compose.onNodeWithText("Разрешить уведомления").assertIsDisplayed()
        screen("AlarmPermission")
        key(KeyEvent.KEYCODE_ESCAPE)
        assertEquals("r 15m Позвонить клиенту", activity.launcher.query)
        assertEquals(true, engine.active().isEmpty())
    }

    @Suppress("DEPRECATION")
    @Test fun toolPermissionGrantArmsOnceAndLateCallbacksCannotRestartAbandonedCommands() {
        val activity = compose.activity
        val engine = ToolAlarms(activity)
        alarmAccess(granted = false)
        val ui = searchTool("r 15m Перерыв")
        key(KeyEvent.KEYCODE_ENTER)
        val request = checkNotNull(shadowOf(activity).lastRequestedPermission)
        alarmAccess()
        compose.runOnIdle {
            activity.onRequestPermissionsResult(request.requestCode, request.requestedPermissions,
                intArrayOf(android.content.pm.PackageManager.PERMISSION_GRANTED))
        }
        assertEquals("Перерыв", engine.active().single().title)
        assertEquals(true, engine.active().single().relative)
        assertEquals(null, ui.alarms.pending)
        key(KeyEvent.KEYCODE_ESCAPE)
        alarmAccess(granted = false)
        searchTool("t 30s")
        key(KeyEvent.KEYCODE_ENTER)
        val closed = checkNotNull(shadowOf(activity).lastRequestedPermission)
        compose.runOnIdle { ui.home() }
        alarmAccess()
        compose.runOnIdle {
            activity.onRequestPermissionsResult(closed.requestCode, closed.requestedPermissions,
                intArrayOf(android.content.pm.PackageManager.PERMISSION_GRANTED))
        }
        assertEquals(Page.HOME, ui.page)
        assertEquals("Перерыв", engine.active().single().title)
    }

    @Test fun toolExactAccessOpensOnlyAndroidSettingsThenWaitsForConfirmation() {
        alarmAccess(exact = false)
        val activity = compose.activity
        val engine = ToolAlarms(activity)
        val ui = searchTool("t 30s Вода")
        key(KeyEvent.KEYCODE_ENTER)
        key(KeyEvent.KEYCODE_ENTER)
        val settings = shadowOf(activity).nextStartedActivity
        assertEquals(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, settings.action)
        assertEquals("package:${activity.packageName}", settings.dataString)
        alarmAccess()
        compose.runOnIdle { ui.alarms.refresh() }
        assertEquals(true, engine.active().isEmpty())
        compose.onNodeWithText("Запустить таймер").performClick()
        assertEquals("Вода", engine.active().single().title)
        assertEquals(null, ui.alarms.pending)
    }

    @Test fun toolInexactSchedulingRequiresAnExplicitChoiceAndPreservesInputOnBack() {
        alarmAccess(exact = false)
        val engine = ToolAlarms(compose.activity)
        val ui = searchTool("t 5m")
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(true, engine.active().isEmpty())
        compose.onNodeWithText("Настроить точное время").assertIsDisplayed()
        screen("AlarmPrecision")
        key(KeyEvent.KEYCODE_ESCAPE)
        assertEquals("t 5m", ui.query)
        key(KeyEvent.KEYCODE_ENTER)
        key(KeyEvent.KEYCODE_J)
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(null, shadowOf(compose.activity).nextStartedActivity)
        assertEquals("Таймер", engine.active().single().title)
        assertEquals(null, ui.alarms.pending)
    }

    @Test fun smartCalculatorAndConversionCopyOnlyOnConfirmation() {
        val activity = compose.activity
        val ui = activity.launcher
        val clip = checkNotNull(activity.getSystemService(android.content.ClipboardManager::class.java))
        clip.setPrimaryClip(android.content.ClipData.newPlainText("test", "before"))
        fun copied() = clip.primaryClip?.getItemAt(0)?.text?.toString()
        for (code in listOf(KeyEvent.KEYCODE_1, KeyEvent.KEYCODE_2, KeyEvent.KEYCODE_5, KeyEvent.KEYCODE_0,
            KeyEvent.KEYCODE_STAR, KeyEvent.KEYCODE_1, KeyEvent.KEYCODE_PERIOD, KeyEvent.KEYCODE_2)) key(code)
        assertEquals("1250*1.2", ui.query)
        compose.onNodeWithText("1500").assertIsDisplayed()
        assertEquals("before", copied())
        screen("Calculate")
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals("1500", copied())
        assertEquals(Page.HOME, ui.page)
        compose.runOnIdle { "2,5 км в м".forEach(ui::type) }
        compose.onNodeWithText("Конвертер").assertIsDisplayed()
        screen("Convert")
        compose.onNodeWithText("2500").performClick()
        assertEquals("2500", copied())
        assertEquals(null, shadowOf(activity).nextStartedActivity)
    }

    @Test fun smartWebPhoneAndMailArePreviewsUntilExplicitEnter() {
        val activity = compose.activity
        val ui = activity.launcher
        fun preview(query: String, title: String) {
            compose.runOnIdle { ui.search(); ui.changeQuery(query) }
            compose.onNodeWithText(title).assertIsDisplayed()
            assertEquals(null, shadowOf(activity).nextStartedActivity)
        }
        preview("github.com/mihver1/klauncher", "Открыть сайт")
        screen("OpenSite")
        key(KeyEvent.KEYCODE_ENTER)
        val web = shadowOf(activity).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, web.action)
        assertEquals(true, web.hasCategory(Intent.CATEGORY_BROWSABLE))
        assertEquals("https://github.com/mihver1/klauncher", web.dataString)
        preview("+7 (999) 123-45-67", "Набрать номер")
        compose.onNodeWithText("Набрать номер").performClick()
        val dial = shadowOf(activity).nextStartedActivity
        assertEquals(Intent.ACTION_DIAL, dial.action)
        assertEquals("tel", dial.data?.scheme)
        assertEquals("+79991234567", dial.data?.schemeSpecificPart)
        preview("person+demo@example.org", "Написать письмо")
        key(KeyEvent.KEYCODE_ENTER)
        val mail = shadowOf(activity).nextStartedActivity
        assertEquals(Intent.ACTION_SENDTO, mail.action)
        assertEquals("mailto", mail.data?.scheme)
        assertEquals("person+demo@example.org", mail.data?.schemeSpecificPart)
        assertEquals(Page.HOME, ui.page)
        preview("example.org/path", "Открыть сайт")
        key(KeyEvent.KEYCODE_ALT_LEFT)
        assertEquals(null, shadowOf(activity).nextStartedActivity)
        val copy = activity.getSystemService(android.content.ClipboardManager::class.java)?.primaryClip
        assertEquals("https://example.org/path", copy?.getItemAt(0)?.text?.toString())
        compose.runOnIdle { ui.search(); ui.changeQuery("https://exam\nple.org") }
        assertEquals(false, ui.results.any { it is Entry.Direct })
    }

    @Suppress("DEPRECATION")
    @Test fun smartContactsNeverRequestPermissionUntilExplicitConsent() {
        val activity = compose.activity
        val ui = activity.launcher
        val read = android.Manifest.permission.READ_CONTACTS
        compose.runOnIdle { shadowOf(activity.application).denyPermissions(read); ui.refreshPermissions() }
        typeKeys("alex")
        assertEquals(null, shadowOf(activity).lastRequestedPermission)
        key(KeyEvent.KEYCODE_TAB, shift = true)
        assertEquals(SearchTab.PEOPLE, ui.searchTab)
        compose.onNodeWithText("Разрешить чтение").assertIsDisplayed()
        screen("ContactsPermission")
        assertEquals(null, shadowOf(activity).lastRequestedPermission)
        key(KeyEvent.KEYCODE_ENTER)
        compose.runOnIdle {
            val request = checkNotNull(shadowOf(activity).lastRequestedPermission)
            assertEquals(listOf(read), request.requestedPermissions.toList())
            activity.onRequestPermissionsResult(request.requestCode, request.requestedPermissions,
                intArrayOf(android.content.pm.PackageManager.PERMISSION_DENIED))
        }
        assertEquals(false, ui.contacts.allowed)
        assertEquals(true, ui.results.isEmpty())
        key(KeyEvent.KEYCODE_TAB)
        assertEquals(SearchTab.ALL, ui.searchTab)
        assertEquals("alex", ui.query)
        assertEquals("android.content.pm.action.REQUEST_PERMISSIONS", shadowOf(activity).nextStartedActivity?.action)
        assertEquals(null, shadowOf(activity).nextStartedActivity)
    }

    @Suppress("DEPRECATION")
    @Test fun smartContactGrantResumesQueryAndActionsRequireASecondChoice() {
        val activity = compose.activity
        val ui = activity.launcher
        val app = activity.application
        val read = android.Manifest.permission.READ_CONTACTS
        val provider = app.installPhoneStub().apply {
            phone(101, "Алёна Ёлкина", "+7 900 123-45-67")
            phone(102, "Александр Петров", "+7 900 765-43-21")
        }
        compose.runOnIdle { shadowOf(app).denyPermissions(read); ui.refreshPermissions() }
        typeKeys("contacts")
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(SearchTab.PEOPLE, ui.searchTab)
        compose.runOnIdle { ui.changeQuery("Але") }
        assertEquals(null, provider.uri)
        compose.onNodeWithText("Разрешить чтение").performClick()
        compose.runOnIdle {
            val request = checkNotNull(shadowOf(activity).lastRequestedPermission)
            shadowOf(app).grantPermissions(read)
            activity.onRequestPermissionsResult(request.requestCode, request.requestedPermissions,
                intArrayOf(android.content.pm.PackageManager.PERMISSION_GRANTED))
        }
        assertEquals("android.content.pm.action.REQUEST_PERMISSIONS", shadowOf(activity).nextStartedActivity?.action)
        compose.waitUntil(5000) { compose.waitForIdle(); ui.results.size == 2 }
        compose.onNodeWithText("Алёна Ёлкина").assertIsDisplayed()
        screen("Contacts")
        compose.onNodeWithText("Алёна Ёлкина").performClick()
        assertEquals(Page.PERSON, ui.page)
        assertEquals(null, shadowOf(activity).nextStartedActivity)
        screen("PersonActions")
        key(KeyEvent.KEYCODE_ESCAPE)
        assertEquals("Але", ui.query)
        key(KeyEvent.KEYCODE_ENTER)
        key(KeyEvent.KEYCODE_M)
        val sms = shadowOf(activity).nextStartedActivity
        assertEquals(Intent.ACTION_SENDTO, sms.action)
        assertEquals("smsto", sms.data?.scheme)
        assertEquals("+79001234567", sms.data?.schemeSpecificPart)
        assertEquals(Page.HOME, ui.page)
        assertEquals(true, ui.contacts.rows.isEmpty())
        assertEquals(null, ui.contacts.selected)
    }

    @Test fun smartContactsRespectAppOnlyModeSupersededQueriesAndRevocation() {
        val activity = compose.activity
        val ui = activity.launcher
        val app = activity.application
        val read = android.Manifest.permission.READ_CONTACTS
        val provider = app.installPhoneStub().apply {
            phone(101, "Alice Smith", "+1 555 0123")
            phone(102, "Bob Bell", "+1 555 0189")
        }
        compose.runOnIdle {
            shadowOf(app).grantPermissions(read)
            ui.refreshPermissions()
            ui.search()
            ui.changeQuery("gh Alice")
            assertEquals(false, ui.contacts.loading)
            ui.changeQuery("alice@example.org")
            assertEquals(false, ui.contacts.loading)
            ui.changeQuery("10 km to mi")
            assertEquals(false, ui.contacts.loading)
            ui.changeSearchTab(SearchTab.APPS)
            ui.changeQuery("Alice")
            assertEquals(false, ui.contacts.loading)
            ui.changeSearchTab(SearchTab.ALL)
            assertEquals(true, ui.contacts.loading)
            ui.changeQuery("Bob")
        }
        compose.waitUntil(5000) { compose.waitForIdle(); !ui.contacts.loading }
        assertEquals("bob", provider.uri?.lastPathSegment)
        compose.onNodeWithText("Bob Bell").performClick()
        key(KeyEvent.KEYCODE_D)
        val dial = shadowOf(activity).nextStartedActivity
        assertEquals(Intent.ACTION_DIAL, dial.action)
        assertEquals("+15550189", dial.data?.schemeSpecificPart)
        typeKeys("alice")
        compose.waitUntil(5000) { compose.waitForIdle(); ui.contacts.rows.size == 1 }
        compose.onNodeWithText("Alice Smith").performClick()
        compose.onNodeWithText("Открыть контакт").performClick()
        val card = shadowOf(activity).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, card.action)
        assertEquals(android.provider.ContactsContract.Contacts.getLookupUri(101, "key-101"), card.data)
        typeKeys("bob")
        compose.waitUntil(5000) { compose.waitForIdle(); ui.contacts.rows.size == 1 }
        compose.onNodeWithText("Bob Bell").performClick()
        compose.runOnIdle { shadowOf(app).denyPermissions(read) }
        key(KeyEvent.KEYCODE_D)
        assertEquals(null, shadowOf(activity).nextStartedActivity)
        assertEquals(false, ui.contacts.allowed)
        assertEquals(true, ui.contacts.rows.isEmpty())
        assertEquals(null, ui.contacts.selected)
        assertEquals(Page.SEARCH, ui.page)
    }

    @Test fun updateCommandIsOptInAndWorksAsAManualLinkInBothVariants() {
        val activity = compose.activity
        val ui = activity.launcher
        typeKeys("update")
        compose.onNodeWithText("Обновления KLauncher").assertIsDisplayed()
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(Section.UPDATES, ui.prefs.section)
        assertEquals(BuildConfig.WEATHER_ENABLED, ui.updates.online)
        assertEquals(false, ui.updates.automatic)
        assertEquals(false, ui.updates.busy)
        assertEquals(null, shadowOf(activity).nextStartedActivity)
        screen("Updates")
        if (BuildConfig.WEATHER_ENABLED) {
            compose.onNodeWithText("Проверить сейчас").assertIsDisplayed()
            compose.onNodeWithText("Автопроверка").assertIsDisplayed()
            compose.onNodeWithText("Загружать APK заранее").assertDoesNotExist()
        } else {
            compose.onNodeWithText("Проверить сейчас").assertDoesNotExist()
            compose.onNodeWithText("Автопроверка").assertDoesNotExist()
            compose.onNodeWithText("Сборка Offline").assertIsDisplayed()
        }
        compose.onNodeWithText("Открыть релизы").performClick()
        val intent = shadowOf(activity).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals("https://github.com/mihver1/klauncher/releases/latest", intent.dataString)
    }

    @Test fun quickCommandDoesNotSendWhileTypingAndEncodesTheArgumentOnce() {
        val activity = compose.activity
        val ui = activity.launcher
        typeKeys("gh ")
        compose.onNodeWithText("Ввести запрос").assertIsDisplayed()
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(null, shadowOf(activity).nextStartedActivity)
        typeKeys("klauncher")
        compose.onNodeWithText("GitHub").assertIsDisplayed()
        compose.onNodeWithText("github.com").assertIsDisplayed()
        screen("QuickSearch")
        compose.onNodeWithText("gh klauncher").performClick()
        compose.onNodeWithContentDescription("Запрос").performTextReplacement("gh C++ & Кот")
        assertEquals(null, shadowOf(activity).nextStartedActivity)
        key(KeyEvent.KEYCODE_ENTER)
        val launch = shadowOf(activity).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, launch.action)
        assertEquals("https://github.com/search?q=C%2B%2B%20%26%20%D0%9A%D0%BE%D1%82", launch.dataString)
        assertEquals(Page.HOME, ui.page)
        assertEquals("", ui.query)
        assertEquals(false, ui.editingQuery)
    }

    @Test fun quickCommandDirectoryPreparesPrefixAndAltEditsWithoutLaunching() {
        val ui = compose.activity.launcher
        compose.runOnIdle { ui.type('?') }
        compose.onNodeWithText("GitHub").assertIsDisplayed()
        screen("QuickList")
        key(KeyEvent.KEYCODE_J, shift = true)
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals("gh ", ui.query)
        key(KeyEvent.KEYCODE_ALT_LEFT)
        assertEquals("gh", ui.commands.draft?.prefix)
        screen("QuickEdit")
        compose.onNodeWithContentDescription("Префикс").performTextReplacement("git")
        key(KeyEvent.KEYCODE_ESCAPE)
        assertEquals(null, ui.commands.draft)
        assertEquals("gh", ui.commands.rules[1].prefix)
        assertEquals(null, shadowOf(compose.activity).nextStartedActivity)
    }

    @Test fun quickCommandCreateEditDeleteAndPersistFromSettings() {
        val ui = compose.activity.launcher
        key(KeyEvent.KEYCODE_SPACE, shift = true)
        compose.onNodeWithText("Команды поиска").performClick()
        screen("QuickSettings")
        key(KeyEvent.KEYCODE_N)
        val prefix = compose.onNodeWithContentDescription("Префикс")
        val url = compose.onNodeWithContentDescription("Ссылка")
        prefix.performTextReplacement("GH")
        compose.onNodeWithContentDescription("Название").performTextInput("Документация")
        url.performTextReplacement("https://{q}.example.org/")
        key(KeyEvent.KEYCODE_ENTER, shift = true)
        assertEquals(true, ui.commands.error.startsWith("Нужна ссылка"))
        url.performTextReplacement("https://docs.example.org/search?q=")
        compose.onNodeWithText("+ {q}").performClick()
        key(KeyEvent.KEYCODE_ENTER, shift = true)
        compose.onNodeWithText("Префикс «gh» уже занят").assertIsDisplayed()
        prefix.performTextReplacement("DOC")
        compose.onNodeWithText("Сохранить").performClick()
        assertEquals("doc", ui.commands.rules.first().prefix)
        compose.activityRule.scenario.recreate()
        compose.waitForIdle()
        typeKeys("doc kotlin")
        compose.onNodeWithText("Документация").performClick()
        assertEquals("https://docs.example.org/search?q=kotlin", shadowOf(compose.activity).nextStartedActivity.dataString)
        typeKeys("commands")
        key(KeyEvent.KEYCODE_ENTER)
        compose.onNodeWithText("Документация").performClick()
        compose.onNodeWithContentDescription("Префикс").performTextReplacement("docs")
        key(KeyEvent.KEYCODE_ENTER, shift = true)
        val current = compose.activity.launcher
        assertEquals("docs", current.commands.rules.first().prefix)
        assertEquals(null, current.commands.rules.matchCommand("doc kotlin"))
        key(KeyEvent.KEYCODE_ENTER)
        compose.onNodeWithText("Удалить").performClick()
        compose.onNodeWithText("Отмена").performClick()
        assertEquals("docs", current.commands.draft?.prefix)
        compose.onNodeWithText("Удалить").performClick()
        compose.onNodeWithText("Да, удалить").performClick()
        assertEquals(QuickRule.defaults, CommandStore(compose.activity).load())
    }

    @Test fun quickCommandFromAppActionsAndBuiltInResultsPrefillsExactTargets() {
        val activity = compose.activity
        val ui = activity.launcher
        installApps("example.mail" to "Pocket Mail")
        typeKeys("pocket")
        compose.waitUntil(5000) { compose.waitForIdle(); ui.results.firstOrNull() is Entry.App }
        key(KeyEvent.KEYCODE_ALT_LEFT)
        compose.onNodeWithText("Создать команду").assertIsDisplayed()
        key(KeyEvent.KEYCODE_C)
        assertEquals("example.mail/example.mail.Main", ui.commands.draft?.target)
        compose.onNodeWithContentDescription("Префикс").performTextInput("pm")
        key(KeyEvent.KEYCODE_ENTER, shift = true)
        key(KeyEvent.KEYCODE_ESCAPE)
        typeKeys("pm")
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals("example.mail", shadowOf(activity).nextStartedActivity.component?.packageName)
        typeKeys("accent")
        key(KeyEvent.KEYCODE_ALT_LEFT)
        assertEquals("command:ACCENT", ui.commands.draft?.target)
        compose.onNodeWithContentDescription("Префикс").performTextInput("tint")
        key(KeyEvent.KEYCODE_ENTER, shift = true)
        key(KeyEvent.KEYCODE_ESCAPE)
        typeKeys("tint")
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(Section.ACCENT, ui.prefs.section)
        assertEquals(null, shadowOf(activity).nextStartedActivity)
    }

    @Test fun quickCommandFixedLinkUsesHostAsNameAndDoesNotSwallowExtraWords() {
        val ui = compose.activity.launcher
        compose.runOnIdle { ui.showPreferences(Section.COMMANDS) }
        key(KeyEvent.KEYCODE_N)
        compose.onNodeWithContentDescription("Префикс").performTextInput("repo")
        compose.onNodeWithContentDescription("Ссылка").performTextInput("https://github.com/mihver1/klauncher")
        key(KeyEvent.KEYCODE_ENTER, shift = true)
        assertEquals("github.com", ui.commands.rules.first().title)
        key(KeyEvent.KEYCODE_ESCAPE)
        typeKeys("repo more")
        assertEquals(false, ui.results.any { it is Entry.Quick })
        key(KeyEvent.KEYCODE_ESCAPE)
        typeKeys("repo")
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals("https://github.com/mihver1/klauncher", shadowOf(compose.activity).nextStartedActivity.dataString)
    }

    @Test fun quickCommandApplicationAliasWorksAndNeverOverridesAppAssignment() {
        installApps("example.telegram" to "Telegram")
        val ui = compose.activity.launcher
        typeKeys("commands")
        key(KeyEvent.KEYCODE_ENTER)
        key(KeyEvent.KEYCODE_ENTER)
        editor(EditorInfo.IME_ACTION_NEXT)
        compose.onNodeWithContentDescription("Префикс").performTextReplacement("tg")
        key(KeyEvent.KEYCODE_ALT_LEFT)
        editor(EditorInfo.IME_ACTION_DONE)
        compose.onNodeWithContentDescription("Поиск действия").performTextInput("tel")
        compose.waitUntil(5000) { compose.waitForIdle(); ui.commands.choices.firstOrNull()?.title == "Telegram" }
        key(KeyEvent.KEYCODE_ENTER)
        key(KeyEvent.KEYCODE_ENTER, shift = true)
        assertEquals("Telegram", ui.commands.rules.first().title)
        key(KeyEvent.KEYCODE_ESCAPE)
        key(KeyEvent.KEYCODE_T, 450)
        typeKeys("tg")
        assertEquals(SearchTab.APPS, ui.searchTab)
        assertEquals(false, ui.results.any { it is Entry.Quick })
        key(KeyEvent.KEYCODE_ESCAPE)
        typeKeys("tg")
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals("example.telegram", shadowOf(compose.activity).nextStartedActivity.component?.packageName)
    }

    @Test fun quickCommandInternalTargetUsesRealActionNotAnotherPrefix() {
        val ui = compose.activity.launcher
        compose.runOnIdle { ui.showPreferences(Section.COMMANDS) }
        compose.onNodeWithText("Добавить команду").performClick()
        compose.onNodeWithText("Ссылка или поиск").performClick()
        compose.onNodeWithContentDescription("Поиск действия").performTextReplacement("wifi")
        compose.onNodeWithText("Настройки Wi-Fi").performClick()
        compose.onNodeWithContentDescription("Префикс").performTextReplacement("сеть")
        key(KeyEvent.KEYCODE_ENTER, shift = true)
        key(KeyEvent.KEYCODE_ESCAPE)
        compose.runOnIdle { "СЕТЬ".forEach(ui::type) }
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(Settings.ACTION_WIFI_SETTINGS, shadowOf(compose.activity).nextStartedActivity.action)
    }

    @Test fun quickCommandShareAndDialOnlyPrepareUserConfirmedAndroidActions() {
        val ui = compose.activity.launcher
        val history = shadowOf(compose.activity)
        typeKeys("send hello")
        key(KeyEvent.KEYCODE_ENTER)
        val chooser = history.nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        val payload = chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)!!
        assertEquals(Intent.ACTION_SEND, payload.action)
        assertEquals("hello", payload.getStringExtra(Intent.EXTRA_TEXT))
        compose.runOnIdle {
            ui.commands.edit()
            ui.commands.update(QuickRule("tel", "Телефон", QuickRule.DIAL))
            ui.commands.save()
            "tel *123#".forEach(ui::type)
        }
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(null, history.nextStartedActivity)
        compose.runOnIdle { ui.changeQuery("tel +1 (555) 123-4567") }
        key(KeyEvent.KEYCODE_ENTER)
        val dial = history.nextStartedActivity
        assertEquals(Intent.ACTION_DIAL, dial.action)
        assertEquals("+15551234567", dial.data?.schemeSpecificPart)
    }

    @Test fun quickCommandEmptyListSurvivesReloadAndUnknownActionsCannotRun() {
        val activity = compose.activity
        val store = CommandStore(activity)
        store.save(emptyList())
        assertEquals(emptyList<QuickRule>(), CommandStore(activity).load())
        compose.runOnIdle {
            val missing = QuickRule("old", "Удалено", "example.missing/Main")
            activity.launcher.select(Entry.Quick(Invocation(missing)))
        }
        assertEquals(null, shadowOf(activity).nextStartedActivity)
    }

    @Test fun settingsWorkByKeyboardAndTouchAndColorSurvivesRecreation() {
        val ui = compose.activity.launcher
        key(KeyEvent.KEYCODE_SPACE, shift = true)
        assertEquals(Page.PREFERENCES, ui.page)
        compose.onNodeWithText("Цвет акцента").assertIsDisplayed()
        screen("Settings")
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(Section.ACCENT, ui.prefs.section)
        key(KeyEvent.KEYCODE_J, shift = true)
        compose.onNodeWithText("Янтарь").assertIsDisplayed()
        key(KeyEvent.KEYCODE_K)
        assertEquals(Tint.CORAL, ui.prefs.tint)
        compose.onNodeWithContentDescription("Мята").performClick()
        assertEquals(Tint.MINT, ui.prefs.tint)
        compose.runOnIdle { ui.refreshDay(java.time.ZonedDateTime.parse("2026-12-28T14:32:00+03:00[Europe/Moscow]")) }
        screen("Palette")
        key(KeyEvent.KEYCODE_ENTER)
        key(KeyEvent.KEYCODE_ESCAPE)
        assertEquals(Page.HOME, ui.page)
        compose.activityRule.scenario.recreate()
        compose.waitForIdle()
        assertEquals(Tint.MINT, compose.activity.launcher.prefs.tint)
        compose.onNodeWithText("Настройки").performClick()
        compose.onNodeWithText("Мята").assertIsDisplayed()
    }

    @Test fun choosingCalDavOnlyPersistsAndAllVisibleRestoresGoogle() {
        val now = java.time.ZonedDateTime.parse("2026-12-28T14:32:00+03:00[Europe/Moscow]")
        val ui = compose.activity.launcher
        connectCalendars(now)
        compose.runOnIdle { ui.refreshDay(now) }
        compose.waitUntil(5_000) { compose.waitForIdle(); ui.agenda.meetings.size == 3 }
        "caldav".forEach { key(KeyEvent.KEYCODE_A + (it - 'a')) }
        compose.onNodeWithText("Календари и CalDAV").assertIsDisplayed()
        key(KeyEvent.KEYCODE_ENTER)
        compose.waitUntil(5_000) { compose.waitForIdle(); ui.prefs.sources?.size == 2 }
        compose.onNodeWithText("DAVx⁵ · work").assertIsDisplayed()
        key(KeyEvent.KEYCODE_J)
        key(KeyEvent.KEYCODE_ENTER)
        compose.onNodeWithText("Открыть DAVx⁵").assertIsDisplayed()
        screen("CalDAV")
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals("https://www.davx5.com/", shadowOf(compose.activity).nextStartedActivity.dataString)
        key(KeyEvent.KEYCODE_J)
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(Settings.ACTION_SYNC_SETTINGS, shadowOf(compose.activity).nextStartedActivity.action)
        key(KeyEvent.KEYCODE_ESCAPE)
        key(KeyEvent.KEYCODE_J, shift = true)
        key(KeyEvent.KEYCODE_J, shift = true)
        key(KeyEvent.KEYCODE_ENTER)
        compose.waitUntil(5_000) { compose.waitForIdle(); ui.agenda.meetings.size == 1 }
        assertEquals("Стоматолог", ui.agenda.meetings.single().title)
        assertEquals(setOf(2L), Preferences(compose.activity, ui).selected)
        screen("Calendars")
        compose.onNodeWithText("Работа").performClick()
        compose.waitUntil(5_000) { compose.waitForIdle(); ui.agenda.meetings.isEmpty() }
        assertEquals(emptySet<Long>(), Preferences(compose.activity, ui).selected)
        compose.onNodeWithText("Все видимые").performClick()
        compose.waitUntil(5_000) { compose.waitForIdle(); ui.agenda.meetings.size == 3 }
        assertEquals(null, Preferences(compose.activity, ui).selected)
        key(KeyEvent.KEYCODE_ESCAPE)
        assertEquals(Page.HOME, ui.page)
    }

    @Test fun searchCommandsAndWeatherRespectTheInstalledVariant() {
        val ui = compose.activity.launcher
        val index = SearchIndex()
        fun match(query: String) = (index.find(query, SearchTab.ACTIONS).firstOrNull() as? Entry.Action)?.command
        assertEquals(Command.PREFERENCES, match("settings"))
        assertEquals(Command.ACCENT, match("accent"))
        assertEquals(Command.ACCENT, match("цвет"))
        assertEquals(Command.CALENDARS, match("caldav"))
        val place = City("Москва", "Москва", "Россия", 55.75, 37.62)
        val store = WeatherStore(compose.activity)
        if (!BuildConfig.WEATHER_ENABLED) {
            assertEquals(null, match("weather"))
            compose.onNodeWithText("Погода").assertDoesNotExist()
            store.saveCity(place)
            val noNetwork = WeatherState(compose.activity, kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined),
                { throw AssertionError("Unexpected lookup") }, { throw AssertionError("Unexpected forecast") })
            noNetwork.edit("Test")
            noNetwork.search()
            noNetwork.select(place)
            noNetwork.refresh(force = true)
            assertEquals(null, noNetwork.city)
            key(KeyEvent.KEYCODE_SPACE, shift = true)
            compose.onNodeWithText("Погода").assertDoesNotExist()
            return
        }
        assertEquals(Command.WEATHER, match("weather"))
        compose.onNodeWithText("Погода").performClick()
        compose.onNodeWithText("Название города").assertIsDisplayed()
        key(KeyEvent.KEYCODE_ENTER)
        compose.onNodeWithText("Введи хотя бы две буквы").assertIsDisplayed()
        val cityInput = editor(EditorInfo.IME_ACTION_SEARCH)
        compose.runOnIdle { cityInput.commitText("Москва", 1) }
        compose.runOnIdle { assertEquals("Москва", ui.weather.query) }
        assertEquals(false, ui.weather.searching)
        assertEquals(null, store.city())
        screen("CitySearch")
        key(KeyEvent.KEYCODE_ESCAPE)
        assertEquals("", ui.weather.query)
        assertEquals(Page.HOME, ui.page)
        store.saveCity(place)
        store.saveConditions(place, Conditions(-6, 73, true, System.currentTimeMillis()))
        compose.activityRule.scenario.recreate()
        compose.onNodeWithText("−6°").assertIsDisplayed()
        compose.onNodeWithText("−6°").performClick()
        compose.onNodeWithText("Снег", substring = true).assertIsDisplayed()
        screen("Weather")
        key(KeyEvent.KEYCODE_J)
        key(KeyEvent.KEYCODE_ENTER)
        compose.onNodeWithText("Название города").assertIsDisplayed()
        key(KeyEvent.KEYCODE_ESCAPE)
        compose.onNodeWithText("Отключить погоду").performClick()
        assertEquals(null, store.city())
        assertEquals(null, store.cached())
        compose.onNodeWithText("Погода").assertIsDisplayed()
    }

    private fun universalReady(ui: Launcher) {
        compose.waitUntil(5_000) {
            compose.waitForIdle()
            !ui.contacts.loading && !ui.universal.loading && ui.ready
        }
    }

    private fun enableTestHistory(ui: Launcher, message: String) {
        compose.runOnIdle {
            val now = System.currentTimeMillis()
            val item = HubItem("chat-a", "test.chat", "Чат", "Ирина", message, now - 100, true, true, true)
            ui.updateHub(HubState(true, listOf(item)))
            ui.showHub()
            ui.hubTools.openHistory()
            ui.hubTools.configureHistory()
            ui.hubTools.move(1)
            ui.hubTools.enter()
            val store = dev.klauncher.hub.HubHistory(compose.activity)
            store.clear(now - 2_000)
            check(store.record(listOf(item), now).size == 1)
            ui.home()
        }
    }

    @Test fun universalResultsOpenTheExactRecordsAndBackRestoresTheSelection() {
        val activity = compose.activity
        val ui = populateAgenda()
        val read = android.Manifest.permission.READ_CONTACTS
        shadowOf(activity.application).grantPermissions(read)
        activity.application.installPhoneStub().phone(109, "Стоматолог Анна", "+7 900 222-11-00")
        alarmAccess()
        val alarms = ToolAlarms(activity)
        compose.runOnIdle {
            ui.contacts.refresh()
            ui.shelf.addNote("Стоматолог: взять снимок")
            ui.shelf.addNote("Адрес стоматолога: Лесная 3")
            val at = sampleTime.plusDays(1).toInstant().toEpochMilli()
            val future = maxOf(at, System.currentTimeMillis() + 86_400_000L)
            checkNotNull(alarms.schedule("Не связано", future - 60_000, false))
            checkNotNull(alarms.schedule("Стоматолог · позвонить", future, false))
            checkNotNull(alarms.schedule("Стоматолог · таймер", future, true))
        }
        enableTestHistory(ui, "Стоматолог ждёт завтра")
        compose.runOnIdle {
            ui.showPreferences(Section.SOURCES)
            ui.prefs.options().single { it.label == "История Hub" }.activate()
            assertEquals(true, ui.sources.history)
        }
        screen("SearchSources")
        searchTool("стоматолог")
        universalReady(ui)
        val kinds = ui.results.filterIsInstance<Entry.Local>().map { it.hit.source }
        assertEquals(listOf(LocalSource.EVENT, LocalSource.NOTE, LocalSource.REMINDER, LocalSource.HISTORY,
            LocalSource.NOTE), kinds)
        assertEquals(true, ui.results.first() is Entry.Person)
        screen("UniversalSearch")
        val original = ui.results.map { it.index.id }
        fun visit(kind: LocalSource, page: Page, check: () -> Unit) {
            val index = ui.results.indexOfFirst { it is Entry.Local && it.hit.source == kind }
            compose.runOnIdle { ui.move(index - ui.cursor) }
            key(KeyEvent.KEYCODE_ENTER)
            assertEquals(page, ui.page)
            check()
            key(KeyEvent.KEYCODE_ESCAPE)
            universalReady(ui)
            assertEquals(Page.SEARCH, ui.page)
            assertEquals("стоматолог", ui.query)
            assertEquals(false, ui.editingQuery)
            assertEquals(original, ui.results.map { it.index.id })
            assertEquals(index, ui.cursor)
        }
        visit(LocalSource.EVENT, Page.CALENDAR) {
            awaitCalendar { ui.planner.details != null }
            assertEquals(178L, ui.planner.picked?.id)
        }
        visit(LocalSource.NOTE, Page.SHELF) {
            assertEquals(true, ui.shelf.reading)
            assertEquals("Адрес стоматолога: Лесная 3", ui.shelf.selected?.text)
        }
        visit(LocalSource.REMINDER, Page.ALARMS) {
            assertEquals(null, ui.alarms.confirming)
            assertEquals("Стоматолог · позвонить", ui.alarms.items[ui.alarms.cursor].title)
        }
        visit(LocalSource.HISTORY, Page.HUB) {
            assertEquals("Стоматолог ждёт завтра", ui.hubTools.detail?.body)
            key(KeyEvent.KEYCODE_D)
            assertEquals(HubPane.DETAIL, ui.hubTools.pane)
        }
        assertEquals(3, alarms.active().size)
        assertEquals(null, shadowOf(activity).nextStartedActivity)
        assertEquals(null, shadowOf(activity).lastRequestedPermission)
    }

    @Test fun universalHubRequiresAnOptInAndNeverMatchesHiddenOrDisconnectedText() {
        val ui = compose.activity.launcher
        enableTestHistory(ui, "Личный документ")
        searchTool("докУмент")
        universalReady(ui)
        assertEquals(false, ui.results.any { it is Entry.Local })
        compose.runOnIdle { ui.showPreferences(Section.SOURCES) }
        compose.onNodeWithText("История Hub").performClick()
        searchTool("документ")
        universalReady(ui)
        val hit = ui.results.filterIsInstance<Entry.Local>().single()
        assertEquals(LocalSource.HISTORY, hit.hit.source)
        compose.runOnIdle { ui.hubTools.togglePrivacy() }
        universalReady(ui)
        assertEquals(false, ui.results.any { it is Entry.Local })
        compose.runOnIdle { ui.select(hit); ui.hubTools.togglePrivacy() }
        universalReady(ui)
        assertEquals(Page.SEARCH, ui.page)
        assertEquals(true, ui.results.any { it is Entry.Local })
        compose.runOnIdle { ui.updateHub(HubState()) }
        assertEquals(false, ui.results.any { it is Entry.Local })
        universalReady(ui)
        assertEquals(false, ui.results.any { it is Entry.Local })
    }

    @Test fun universalFiltersRespectVoiceCommandsAliasesAndExplicitContactSearch() {
        val activity = compose.activity
        val ui = activity.launcher
        val phones = activity.application.installPhoneStub().apply { phone(81, "Артём", "+7 900 123-45-70") }
        compose.runOnIdle {
            shadowOf(activity.application).grantPermissions(android.Manifest.permission.READ_CONTACTS)
            ui.contacts.refresh()
            ui.shelf.addNote("Артём: билет на поезд")
            TextStore(activity, ToolKind.CLIP).save(SavedText(text = "Артём: секрет"))
            ui.showPreferences(Section.SOURCES)
        }
        compose.onNodeWithText("Контакты").performClick()
        searchTool("артем")
        universalReady(ui)
        assertEquals(1, ui.results.filterIsInstance<Entry.Local>().size)
        assertEquals(null, phones.uri)
        compose.runOnIdle { ui.changeSearchTab(SearchTab.PEOPLE) }
        universalReady(ui)
        assertEquals("Артём", ui.results.single().title)
        compose.runOnIdle {
            ui.changeSearchTab(SearchTab.ALL)
            ui.changeQuery("артем")
            ui.changeQuery("артем".repeat(110))
            assertEquals(true, ui.queryTooLong)
            assertEquals(true, ui.results.isEmpty())
            for (value in listOf("а", "? артем", "gh артем", "n артем", "t 20m артем", "1+2", "example.org")) {
                ui.changeQuery(value)
                assertEquals(value, false, ui.universal.loading)
                assertEquals(value, true, ui.universal.rows.isEmpty())
            }
            ui.showVoice()
            ui.previewSpeech("заметка артем", 1900)
            assertEquals(true, ui.results.single() is Entry.Tool)
            assertEquals(false, ui.universal.loading)
            ui.showVoice()
            ui.previewSpeech("артем билет", 1200)
        }
        universalReady(ui)
        assertEquals(LocalSource.NOTE, (ui.results.single() as Entry.Local).hit.source)
        compose.runOnIdle { ui.enter(); ui.back() }
        universalReady(ui)
        assertEquals(1200L, ui.speechMillis)
        assertEquals("артем билет", ui.query)
        compose.runOnIdle {
            ui.changeSearchTab(SearchTab.APPS)
            assertEquals(true, ui.universal.rows.isEmpty())
            ui.changeSearchTab(SearchTab.ACTIONS)
            assertEquals(true, ui.universal.rows.isEmpty())
            ui.showPreferences(Section.SOURCES)
        }
        compose.onNodeWithText("Заметки").performClick()
        searchTool("артем")
        universalReady(ui)
        assertEquals(false, ui.results.any { it is Entry.Local })
        assertEquals(false, SearchSources(activity, ui).notes)
    }

    @Test fun universalNewQueryOrLeavingSearchCannotRunAnOldRow() {
        val ui = compose.activity.launcher
        compose.runOnIdle { ui.shelf.addNote("Билет на поезд"); ui.shelf.addNote("Чек такси") }
        searchTool("поезд")
        universalReady(ui)
        val old = ui.results.filterIsInstance<Entry.Local>().single()
        compose.runOnIdle {
            ui.changeQuery("билет")
            ui.changeQuery("такси")
            ui.select(old)
            assertEquals(Page.SEARCH, ui.page)
        }
        universalReady(ui)
        assertEquals("Чек такси", ui.results.filterIsInstance<Entry.Local>().single().title)
        compose.runOnIdle { ui.changeQuery("поезд"); ui.home(); ui.select(old) }
        assertEquals(Page.HOME, ui.page)
        assertEquals(false, ui.universal.loading)
        assertEquals(true, ui.universal.rows.isEmpty())
    }

    private fun connectCalendars(now: java.time.ZonedDateTime) {
        compose.runOnIdle {
            // Keep the periodic minute tick on the same timeline as the calendar provider.
            compose.activity.launcher.dayClock = { now }
            val app = compose.activity.application
            shadowOf(app).grantPermissions(android.Manifest.permission.READ_CALENDAR)
            check(compose.activity.calendarGranted())
            val provider = CalendarStub(now).also { calendarStub = it }.apply {
                attachInfo(app, android.content.pm.ProviderInfo().apply {
                    authority = android.provider.CalendarContract.AUTHORITY
                    exported = true
                })
            }
            org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(
                android.provider.CalendarContract.AUTHORITY, provider,
            )
        }
    }

    private val sampleTime = java.time.ZonedDateTime.parse("2026-12-28T14:32:00+03:00[Europe/Moscow]")

    private fun awaitCalendar(condition: () -> Boolean) {
        compose.waitUntil(5000) { compose.waitForIdle(); condition() }
    }

    private fun populateAgenda(): Launcher {
        val ui = compose.activity.launcher
        connectCalendars(sampleTime)
        compose.runOnIdle { ui.refreshDay(sampleTime) }
        awaitCalendar { ui.agenda.meetings.size == 3 }
        return ui
    }

    private fun grantCalendarWrite() = compose.runOnIdle {
        shadowOf(compose.activity.application).grantPermissions(android.Manifest.permission.WRITE_CALENDAR)
        check(compose.activity.calendarWriteGranted())
    }

    @Test fun davEventOpensNativelyWithNoWriteConsentAndNeverDispatchesCalendarIntents() {
        val ui = populateAgenda()
        val panel = ui.planner
        compose.runOnIdle {
            shadowOf(compose.activity.application).denyPermissions(android.Manifest.permission.WRITE_CALENDAR)
            ui.prefs.chooseTint(Tint.MINT)
        }
        compose.onNodeWithText("Стоматолог").performClick()
        awaitCalendar { panel.details != null }
        assertEquals(Page.CALENDAR, ui.page)
        assertEquals(178L, panel.picked?.id)
        compose.onNodeWithText("Работа · DAVx⁵").assertIsDisplayed()
        compose.onNodeWithText("Кабинет 12").assertIsDisplayed()
        compose.onNodeWithText("Взять снимок").assertIsDisplayed()
        compose.onNodeWithText("17:30 — 17:45").assertIsDisplayed()
        screen("EventCard")
        assertEquals(null, shadowOf(compose.activity).nextStartedActivity)
        assertEquals(false, compose.activity.calendarWriteGranted())
        key(KeyEvent.KEYCODE_E)
        compose.onNodeWithText("Сохранить").assertIsDisplayed()
        assertEquals(false, compose.activity.calendarWriteGranted())
        assertEquals(null, calendarStub?.lastUpdate)
        screen("EventEditor")
        key(KeyEvent.KEYCODE_ESCAPE)
        awaitCalendar { panel.details != null && panel.draft == null }
        key(KeyEvent.KEYCODE_ESCAPE)
        assertEquals(Page.HOME, ui.page)
        assertEquals(null, shadowOf(compose.activity).nextStartedActivity)
    }

    @Test fun dayHeaderAndAgendaCommandNavigateInternalScheduleIncludingPastAndTomorrow() {
        val ui = populateAgenda()
        val panel = ui.planner
        compose.onNodeWithText("СЕГОДНЯ").performClick()
        awaitCalendar { panel.rows.size == 4 }
        compose.onNodeWithText("Завершено").assertIsDisplayed()
        assertEquals(1, panel.index)
        key(KeyEvent.KEYCODE_J)
        assertEquals(178L, panel.rows[panel.index].id)
        screen("Schedule")
        key(KeyEvent.KEYCODE_ENTER)
        awaitCalendar { panel.details != null }
        assertEquals("Стоматолог", panel.details?.title)
        key(KeyEvent.KEYCODE_ESCAPE)
        awaitCalendar { !panel.loading && panel.rows.size == 4 }
        assertEquals(2, panel.index)
        key(KeyEvent.KEYCODE_L)
        awaitCalendar { panel.rows.singleOrNull()?.id == 1500L }
        assertEquals(sampleTime.toLocalDate().plusDays(1), panel.date)
        compose.onNodeWithContentDescription("Предыдущий день").performClick()
        awaitCalendar { panel.rows.size == 4 }
        key(KeyEvent.KEYCODE_ESCAPE)
        "agenda".forEach { key(KeyEvent.KEYCODE_A + (it - 'a')) }
        compose.onNodeWithText("Календарь KLauncher").assertIsDisplayed()
        key(KeyEvent.KEYCODE_ENTER)
        awaitCalendar { panel.rows.size == 4 }
        assertEquals(Page.CALENDAR, ui.page)
        assertEquals(null, shadowOf(compose.activity).nextStartedActivity)
    }

    @Test fun eventEditsValidateAndPersistOnlyOnExplicitSave() {
        val ui = populateAgenda()
        val panel = ui.planner
        grantCalendarWrite()
        compose.onNodeWithText("Стоматолог").performClick()
        awaitCalendar { panel.details != null }
        compose.onNodeWithText("Изменить").performClick()
        editor(EditorInfo.IME_ACTION_NEXT)
        compose.onNodeWithContentDescription("Название").performTextReplacement("Приём у врача")
        compose.onNodeWithContentDescription("Конец").performTextReplacement("28.12.2026 17:15")
        compose.onNodeWithText("Сохранить").performClick()
        compose.onNodeWithText("Окончание должно быть позже начала").assertIsDisplayed()
        assertEquals(null, calendarStub?.lastUpdate)
        compose.onNodeWithContentDescription("Конец").performTextReplacement("28.12.2026 18:00")
        compose.onNodeWithContentDescription("Место").performTextReplacement("Кабинет 14")
        compose.runOnIdle { ui.refreshDay(sampleTime) }
        assertEquals("Приём у врача", panel.draft?.title)
        key(KeyEvent.KEYCODE_ENTER, shift = true)
        awaitCalendar { panel.details?.title == "Приём у врача" && ui.agenda.meetings[1].title == "Приём у врача" }
        compose.onNodeWithText("17:30 — 18:00").assertIsDisplayed()
        compose.onNodeWithText("Кабинет 14").assertIsDisplayed()
        assertEquals("Взять снимок", panel.details?.description)
        assertEquals(2L, panel.details?.source?.id)
        assertEquals(3, calendarStub?.lastUpdate?.size())
        key(KeyEvent.KEYCODE_ESCAPE)
        compose.onNodeWithText("Приём у врача").assertIsDisplayed()
        assertEquals(null, shadowOf(compose.activity).nextStartedActivity)
    }

    @Test fun syncConflictsAndDiscardNeverOverwriteTheUpdatedEvent() {
        val ui = populateAgenda()
        val panel = ui.planner
        grantCalendarWrite()
        compose.onNodeWithText("Стоматолог").performClick()
        awaitCalendar { panel.details != null }
        key(KeyEvent.KEYCODE_E)
        compose.onNodeWithContentDescription("Описание").performTextReplacement("Черновик")
        compose.runOnIdle { calendarStub!!.changeEvent(178L, android.provider.CalendarContract.Events.TITLE to "С сервера") }
        key(KeyEvent.KEYCODE_ENTER, shift = true)
        awaitCalendar { panel.problem.contains("изменилось") }
        assertEquals("Черновик", panel.draft?.description)
        key(KeyEvent.KEYCODE_ESCAPE)
        compose.onNodeWithText("Продолжить").performClick()
        assertEquals("Черновик", panel.draft?.description)
        compose.onNodeWithText("Отмена").performClick()
        compose.onNodeWithText("Не сохранять").performClick()
        awaitCalendar { panel.details?.title == "С сервера" }
        assertEquals(null, panel.draft)
        assertEquals(null, calendarStub?.lastUpdate)
        assertEquals("Взять снимок", panel.details?.description)
    }

    @Suppress("DEPRECATION")
    @Test fun deniedWriteLeavesDraftForExplicitRetryAfterGrantInAndroidSettings() {
        val ui = populateAgenda()
        val activity = compose.activity
        val panel = ui.planner
        val write = android.Manifest.permission.WRITE_CALENDAR
        compose.runOnIdle { shadowOf(activity.application).denyPermissions(write) }
        compose.onNodeWithText("Стоматолог").performClick()
        awaitCalendar { panel.details != null }
        key(KeyEvent.KEYCODE_E)
        compose.onNodeWithContentDescription("Название").performTextReplacement("Осмотр")
        assertEquals(null, shadowOf(activity).lastRequestedPermission)
        compose.onNodeWithText("Сохранить").performClick()
        compose.runOnIdle {
            val request = checkNotNull(shadowOf(activity).lastRequestedPermission)
            assertEquals(listOf(write), request.requestedPermissions.toList())
            activity.onRequestPermissionsResult(request.requestCode, request.requestedPermissions,
                intArrayOf(android.content.pm.PackageManager.PERMISSION_DENIED))
        }
        awaitCalendar { panel.problem.contains("Нет права на запись") }
        assertEquals("Осмотр", panel.draft?.title)
        assertEquals(null, calendarStub?.lastUpdate)
        assertEquals("Стоматолог", ui.agenda.meetings[1].title)
        grantCalendarWrite()
        assertEquals(null, calendarStub?.lastUpdate)
        key(KeyEvent.KEYCODE_ENTER, shift = true)
        awaitCalendar { !panel.saving && !panel.loading }
        assertEquals(panel.problem, "Осмотр", panel.details?.title)
        assertEquals(null, panel.draft)
        assertEquals(1, calendarStub?.lastUpdate?.size())
    }

    @Suppress("DEPRECATION")
    @Test fun writePermissionCallbackResumesOnlyTheExplicitSave() {
        val ui = populateAgenda()
        val activity = compose.activity
        val panel = ui.planner
        val write = android.Manifest.permission.WRITE_CALENDAR
        compose.runOnIdle { shadowOf(activity.application).denyPermissions(write) }
        compose.onNodeWithText("Стоматолог").performClick()
        awaitCalendar { panel.details != null }
        key(KeyEvent.KEYCODE_E)
        compose.onNodeWithContentDescription("Название").performTextReplacement("Осмотр")
        key(KeyEvent.KEYCODE_ENTER, shift = true)
        compose.runOnIdle {
            val request = checkNotNull(shadowOf(activity).lastRequestedPermission)
            assertEquals(listOf(write), request.requestedPermissions.toList())
            assertEquals(null, calendarStub?.lastUpdate)
            assertEquals("", panel.problem)
            shadowOf(activity.application).grantPermissions(write)
            check(activity.calendarWriteGranted() && activity.calendarGranted())
            activity.onRequestPermissionsResult(request.requestCode, request.requestedPermissions,
                intArrayOf(android.content.pm.PackageManager.PERMISSION_GRANTED))
            check(panel.saving || panel.draft == null) { "Write not started: ${panel.problem}" }
        }
        awaitCalendar { !panel.saving && !panel.loading }
        assertEquals(panel.problem, "Осмотр", panel.details?.title)
        assertEquals(null, panel.draft)
        assertEquals(1, calendarStub?.lastUpdate?.size())
    }

    @Test fun allDayDatesStayInclusiveAndTheDayViewHonorsDavOnlySelection() {
        val ui = populateAgenda()
        val panel = ui.planner
        val midnight = sampleTime.toLocalDate().atStartOfDay(java.time.ZoneOffset.UTC)
        grantCalendarWrite()
        compose.runOnIdle {
            calendarStub!!.event(2, midnight, "Отпуск", midnight.plusDays(2), allDay = true, id = 900)
            ui.showPreferences(Section.CALENDARS)
        }
        awaitCalendar { ui.prefs.sources?.size == 2 }
        compose.onNodeWithText("Общий").performClick()
        key(KeyEvent.KEYCODE_ESCAPE)
        compose.onNodeWithText("СЕГОДНЯ").performClick()
        awaitCalendar { panel.rows.size == 2 }
        assertEquals(listOf("Отпуск", "Стоматолог"), panel.rows.map { it.title })
        compose.onNodeWithText("Отпуск").performClick()
        awaitCalendar { panel.details != null }
        compose.onNodeWithText("Весь день").assertIsDisplayed()
        key(KeyEvent.KEYCODE_E)
        assertEquals(EventTimes("28.12.2026", "29.12.2026"), panel.draft?.times)
        compose.onNodeWithContentDescription("Конец").performTextReplacement("30.12.2026")
        compose.onNodeWithText("Сохранить").performClick()
        awaitCalendar { panel.details?.meeting?.end == midnight.plusDays(3).toInstant().toEpochMilli() }
        compose.onNodeWithText("28 декабря 2026 — 30 декабря 2026").assertIsDisplayed()
        assertEquals(2L, panel.details?.source?.id)
    }

    @Test fun recurringEventCanBeReadButNeverOpensTheEditor() {
        val ui = populateAgenda()
        val panel = ui.planner
        compose.runOnIdle {
            calendarStub!!.changeEvent(178, android.provider.CalendarContract.Events.RRULE to "FREQ=WEEKLY")
        }
        compose.onNodeWithText("Стоматолог").performClick()
        awaitCalendar { panel.details != null }
        compose.onNodeWithText("Только чтение").assertIsDisplayed()
        compose.onNodeWithText("Изменить").assertDoesNotExist()
        key(KeyEvent.KEYCODE_E)
        assertEquals(null, panel.draft)
        assertEquals(null, calendarStub?.lastUpdate)
        key(KeyEvent.KEYCODE_D)
        awaitCalendar { panel.rows.size == 4 }
        assertEquals(null, shadowOf(compose.activity).nextStartedActivity)
    }

    @Test fun inboxMaintainsSelectionThroughUpdatesAndReplyIsEditable() {
        val now = java.time.ZonedDateTime.parse("2026-12-28T14:32:00+03:00[Europe/Moscow]")
        val items = listOf(
            item("Аня", "Telegram", "В семь встречаемся у входа?", now.minusMinutes(2), true),
            item("GitHub", "Почта", "Pull request #84 одобрен", now.minusMinutes(10)),
            item("Саша", "Telegram", "Закинул макет к встрече", now.minusMinutes(17), true),
            item("Мама", "Звонки", "Пропущенный вызов", now.minusMinutes(44)),
            item("Код", "SMS", "Заказ принят", now.minusHours(1)),
        )
        val ui = compose.activity.launcher
        val state = HubState(true, items, MediaLine("Says", "Nils Frahm"))
        connectCalendars(now)
        compose.runOnIdle {
            ui.refreshDay(now)
            ui.updateHub(state)
        }
        compose.waitUntil(5000) {
            compose.waitForIdle() // Drain the IO result on Robolectric’s paused main looper.
            ui.agenda.allowed
        }
        assertEquals(3, ui.agenda.meetings.size)
        compose.onNodeWithText("Дизайн-ревью").assertIsDisplayed()
        compose.onNodeWithText("через 28 мин").assertIsDisplayed()
        compose.onNodeWithText("Says").assertIsDisplayed()
        screen("Day")
        if (BuildConfig.WEATHER_ENABLED) {
            val sample = City("Москва", "Москва", "Россия", 55.75, 37.62)
            val store = WeatherStore(compose.activity)
            store.saveCity(sample)
            store.saveConditions(sample, Conditions(-6, 73, true, System.currentTimeMillis()))
            compose.runOnIdle {
                ui.weather.select(sample) // Uses the fresh cache; no network or real device data.
                ui.prefs.chooseTint(Tint.MINT)
            }
            compose.onNodeWithText("−6°").assertIsDisplayed()
            screen("Glance")
        }
        key(KeyEvent.KEYCODE_SPACE)
        compose.onNodeWithText("Аня").assertIsDisplayed()
        screen("Inbox")
        key(KeyEvent.KEYCODE_J)
        assertEquals("GitHub", ui.currentNotice?.title)
        compose.runOnIdle { ui.updateHub(state.copy(items = items.drop(1))) }
        assertEquals("GitHub", ui.currentNotice?.title)
        key(KeyEvent.KEYCODE_F)
        assertEquals("Саша", ui.currentNotice?.title)
        key(KeyEvent.KEYCODE_R)
        compose.onNodeWithText("Ответить…").assertIsDisplayed()
        compose.onNode(hasSetTextAction()).performTextInput("Сейчас посмотрю")
        assertEquals("Сейчас посмотрю", ui.replyDraft)
        screen("Reply")
        key(KeyEvent.KEYCODE_ENTER) // No live pending intent: preserve the draft on failure.
        assertEquals("Сейчас посмотрю", ui.replyDraft)
        key(KeyEvent.KEYCODE_ESCAPE)
        assertEquals("", ui.replyDraft)
        key(KeyEvent.KEYCODE_SPACE)
        compose.onNodeWithText("СЕГОДНЯ").assertIsDisplayed()
    }

    private fun item(title: String, app: String, body: String, time: java.time.ZonedDateTime, person: Boolean = false) =
        HubItem(title, app, app, title, body, time.toInstant().toEpochMilli(), person, true, person)

    @Test fun searchWithoutArrowKeysAndAssignFromActions() {
        installApps("example.telegram" to "Telegram", "example.termux" to "Termux", "example.teams" to "Teams")
        key(KeyEvent.KEYCODE_T)
        key(KeyEvent.KEYCODE_E)
        val ui = compose.activity.launcher
        compose.waitUntil(5_000) {
            compose.waitForIdle()
            ui.results.size >= 3
        }
        screen("Matches")
        key(KeyEvent.KEYCODE_J, shift = true)
        assertEquals(1, ui.cursor)
        key(KeyEvent.KEYCODE_ALT_LEFT)
        compose.onNodeWithText("Назначить клавишу").assertIsDisplayed()
        key(KeyEvent.KEYCODE_B)
        key(KeyEvent.KEYCODE_T)
        assertEquals("Telegram", ui.bound('T')?.label)
    }

    @Suppress("DEPRECATION")
    private fun installApps(vararg apps: Pair<String, String>) {
        val activity = compose.activity
        // The shadow PackageManager iterates a mutable list on the catalog IO thread.
        // Wait for its initial read, then publish all fixtures before triggering a single refresh.
        compose.waitUntil(5_000) {
            compose.waitForIdle()
            activity.launcher.ready
        }
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        for ((appId, label) in apps) {
            val resolver = ResolveInfo().apply {
                activityInfo = ActivityInfo().apply {
                    packageName = appId
                    name = "$appId.Main"
                    exported = true
                    applicationInfo = ApplicationInfo().apply { packageName = appId }
                }
                nonLocalizedLabel = label
            }
            shadowOf(activity.packageManager).addResolveInfoForIntent(intent, resolver)
            // Macro preflight re-queries MAIN/LAUNCHER scoped to this package, not the entire catalog.
            shadowOf(activity.packageManager).addResolveInfoForIntent(Intent(intent).setPackage(appId), resolver)
        }
        compose.runOnIdle {
            val uri = android.net.Uri.parse("package:${apps.first().first}")
            activity.sendBroadcast(Intent(Intent.ACTION_PACKAGE_CHANGED, uri))
        }
    }

    private fun readyForHold() {
        compose.waitUntil(5_000) { compose.waitForIdle(); compose.activity.launcher.ready }
    }

    private fun actionFor(code: Int, shift: Boolean = false) {
        readyForHold()
        key(code, 450, shift)
        assertEquals(Page.SEARCH, compose.activity.launcher.page)
        key(KeyEvent.KEYCODE_ALT_LEFT)
        assertEquals(Page.POWER, compose.activity.launcher.page)
    }

    @Test fun taskQuickCaptureIsExplicitSearchableAndNeverReplayedByAStaleTap() {
        val ui = searchTool("todo Купить молоко")
        val panel = ui.tasks
        val stale = ui.results.single() as Entry.TaskCommand
        assertEquals(0, panel.store.items.size)
        assertEquals(false, ui.universal.loading)
        screen("TaskCapture")
        compose.runOnIdle {
            ui.changeQuery("todo Забрать отчёт")
            ui.select(stale)
            assertEquals(0, panel.store.items.size)
            ui.changeQuery("todo " + "я".repeat(512))
            ui.enter()
            assertEquals(0, panel.store.items.size)
            ui.changeQuery("todo Купить молоко")
        }
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(Page.HOME, ui.page)
        val task = panel.store.items.single()
        assertEquals("Купить молоко", task.title)
        assertEquals(QueueId.INBOX, task.queueId)
        assertEquals(TaskStatus.BACKLOG, task.status)
        compose.runOnIdle { ui.select(stale) }
        assertEquals(1, panel.store.items.size)
        searchTool("todo")
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(Page.TASKS, ui.page)
        assertEquals(TaskTab.ALL, panel.tab)
        compose.onNodeWithText(task.title).performClick()
        assertEquals(task.id, panel.current?.id)
        key(KeyEvent.KEYCODE_B)
        editor()
        compose.onNode(hasSetTextAction()).performTextReplacement("Сыр и хлеб\nЗелёный чай")
        screen("TaskBody")
        key(KeyEvent.KEYCODE_ENTER, shift = true)
        assertEquals(TaskPane.CARD, panel.pane)
        assertEquals("Сыр и хлеб\nЗелёный чай", panel.current?.body)
        screen("TaskCard")
        searchTool("молоко зеленый")
        universalReady(ui)
        val found = ui.results.filterIsInstance<Entry.Local>().single()
        assertEquals(task.id, (found.hit as LocalHit.Task).id)
        assertEquals(task.title, found.title)
        compose.onNodeWithText("Зелёный", substring = true).assertDoesNotExist()
        compose.onNodeWithText(task.title).performClick()
        assertEquals(TaskPane.CARD, panel.pane)
        key(KeyEvent.KEYCODE_ESCAPE)
        universalReady(ui)
        assertEquals(Page.SEARCH, ui.page)
        assertEquals("молоко зеленый", ui.query)
        assertEquals(found.index.id, ui.results[ui.cursor].index.id)
        compose.runOnIdle {
            ui.showPreferences(Section.SOURCES)
            ui.prefs.options().single { it.label == "Задачи" }.activate()
            assertEquals(false, SearchSources(compose.activity, ui).tasks)
        }
        searchTool("молоко")
        universalReady(ui)
        assertEquals(false, ui.results.any { it is Entry.Local && it.hit is LocalHit.Task })
        compose.runOnIdle { ui.select(found) }
        assertEquals(Page.SEARCH, ui.page)
        searchTool("todo")
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(Page.TASKS, ui.page)
        assertEquals(null, shadowOf(compose.activity).nextStartedActivity)
        assertEquals(null, shadowOf(compose.activity).lastRequestedPermission)
    }

    @Test fun taskQueueEditorKeepsIdentityAndNextTurnThroughMoveDoneAndReopen() {
        val ui = searchTool("queues")
        val panel = ui.tasks
        key(KeyEvent.KEYCODE_ENTER)
        key(KeyEvent.KEYCODE_N)
        editor(EditorInfo.IME_ACTION_DONE)
        compose.onNode(hasSetTextAction()).performTextReplacement("inbox")
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(true, panel.problem.isNotEmpty())
        compose.onNode(hasSetTextAction()).performTextReplacement("Проект")
        compose.onNodeWithText("Сохранить").performClick()
        val folder = checkNotNull(panel.queue).id
        key(KeyEvent.KEYCODE_R)
        compose.onNode(hasSetTextAction()).performTextReplacement("Работа")
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(folder, panel.queue?.id)
        key(KeyEvent.KEYCODE_N)
        val input = editor(EditorInfo.IME_ACTION_DONE)
        compose.runOnIdle { input.commitText("Сверить договор", 1) }
        compose.runOnIdle { input.performEditorAction(EditorInfo.IME_ACTION_DONE) }
        compose.waitForIdle()
        val task = checkNotNull(panel.current)
        assertEquals(folder, task.queueId)
        assertEquals("Сверить договор", task.title)
        key(KeyEvent.KEYCODE_E)
        compose.onNode(hasSetTextAction()).performTextReplacement("Уточнить сроки")
        key(KeyEvent.KEYCODE_ENTER)
        key(KeyEvent.KEYCODE_S)
        compose.onNodeWithText("В работе").performClick()
        assertEquals(TaskStatus.IN_PROGRESS, panel.current?.status)
        key(KeyEvent.KEYCODE_W)
        compose.onNodeWithText("Жду").performClick()
        key(KeyEvent.KEYCODE_T)
        key(KeyEvent.KEYCODE_ESCAPE)
        key(KeyEvent.KEYCODE_X)
        assertEquals(TaskPane.LIST, panel.pane)
        assertEquals(true, panel.problem.isNotEmpty())
        key(KeyEvent.KEYCODE_ENTER)
        key(KeyEvent.KEYCODE_Q)
        compose.onNodeWithText("Inbox").performClick()
        assertEquals(task.id, panel.current?.id)
        assertEquals("Уточнить сроки", panel.current?.title)
        assertEquals(QueueId.INBOX, panel.current?.queueId)
        key(KeyEvent.KEYCODE_ESCAPE)
        key(KeyEvent.KEYCODE_X)
        assertEquals(TaskPane.DELETE_QUEUE, panel.pane)
        key(KeyEvent.KEYCODE_Y)
        assertEquals(1, panel.store.queues.size)
        assertEquals(NextTurn.WAITING, panel.store.state(task.id).nextTurn)
        searchTool("todo")
        key(KeyEvent.KEYCODE_ENTER)
        key(KeyEvent.KEYCODE_W)
        assertEquals(0, panel.rows.size)
        key(KeyEvent.KEYCODE_W)
        assertEquals("Уточнить сроки", panel.rows.single().label)
        key(KeyEvent.KEYCODE_D)
        assertEquals(0, panel.rows.size)
        assertEquals(null, panel.store.state(task.id).planned)
        key(KeyEvent.KEYCODE_TAB)
        key(KeyEvent.KEYCODE_TAB)
        key(KeyEvent.KEYCODE_TAB)
        assertEquals(TaskTab.DONE, panel.tab)
        key(KeyEvent.KEYCODE_D)
        assertEquals(TaskStatus.BACKLOG, panel.store.items.single().status)
        assertEquals(NextTurn.WAITING, panel.store.state(task.id).nextTurn)
        compose.runOnIdle { ui.showTasks(id = task.id) }
        key(KeyEvent.KEYCODE_X)
        key(KeyEvent.KEYCODE_ENTER) // Safe default: cancel.
        assertEquals(1, panel.store.items.size)
        key(KeyEvent.KEYCODE_X)
        key(KeyEvent.KEYCODE_Y)
        assertEquals(0, panel.store.items.size)
    }

    @Test fun taskTodayOrderFocusPauseAndReplacementSurviveRecreationAndMidnight() {
        val ui = searchTool("today")
        val panel = ui.tasks
        var now = java.time.ZonedDateTime.parse("2027-02-01T23:40:00+03:00")
        val day = now.toLocalDate()
        compose.runOnIdle { ui.dayClock = { now }; ui.refreshDay() }
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(TaskTab.TODAY, panel.tab)
        val titles = listOf("Сверить смету", "Купить молоко", "Позвонить в мастерскую")
        for (title in titles) {
            key(KeyEvent.KEYCODE_N)
            compose.onNode(hasSetTextAction()).performTextReplacement(title)
            key(KeyEvent.KEYCODE_ENTER)
            key(KeyEvent.KEYCODE_ESCAPE)
        }
        val tasks = panel.store.today(day)
        assertEquals(titles, tasks.map { it.title })
        assertEquals(2, panel.cursor)
        key(KeyEvent.KEYCODE_U)
        compose.onNodeWithText("Выше").performClick()
        assertEquals(0, panel.cursor)
        assertEquals(listOf(tasks[2], tasks[0], tasks[1]), panel.store.today(day))
        screen("TaskToday")
        key(KeyEvent.KEYCODE_F)
        assertEquals(TaskTab.FOCUS, panel.tab)
        assertEquals(tasks[2].id, panel.store.focus?.taskId)
        assertEquals(TaskStatus.BACKLOG, panel.store.items.first { it.id == tasks[2].id }.status)
        compose.runOnIdle { now = now.plusMinutes(4); ui.refreshDay() }
        compose.onNodeWithText("Пауза").performClick()
        screen("TaskFocus")
        compose.runOnIdle { now = now.plusMinutes(6); ui.refreshDay() }
        assertEquals(240_000L, panel.store.focus?.elapsedMillis(now.toInstant()))
        key(KeyEvent.KEYCODE_TAB)
        assertEquals(TaskTab.ALL, panel.tab)
        screen("TaskList")
        compose.onNodeWithText(titles[0]).performClick()
        key(KeyEvent.KEYCODE_F)
        assertEquals(TaskPane.REPLACE, panel.pane)
        key(KeyEvent.KEYCODE_ESCAPE)
        assertEquals(tasks[2].id, panel.store.focus?.taskId)
        key(KeyEvent.KEYCODE_F)
        key(KeyEvent.KEYCODE_Y)
        assertEquals(tasks[0].id, panel.store.focus?.taskId)
        compose.runOnIdle { now = now.plusMinutes(3); ui.refreshDay() }
        key(KeyEvent.KEYCODE_P)
        compose.runOnIdle { ui.home() }
        screen("TaskHome")
        compose.activityRule.scenario.recreate()
        val restored = compose.activity.launcher
        compose.runOnIdle { restored.dayClock = { now }; restored.refreshDay() }
        searchTool("focus")
        key(KeyEvent.KEYCODE_ENTER)
        val store = restored.tasks.store
        assertEquals(TaskTab.FOCUS, restored.tasks.tab)
        assertEquals(tasks[0].id, store.focus?.taskId)
        assertEquals(now.toInstant(), store.focus?.pausedAt)
        assertEquals(listOf(titles[2], titles[0], titles[1]), store.today(day).map { it.title })
        compose.runOnIdle { now = now.plusMinutes(12); restored.refreshDay() }
        assertEquals(0, store.today(now.toLocalDate()).size)
        key(KeyEvent.KEYCODE_P)
        compose.runOnIdle { now = now.plusMinutes(2); restored.refreshDay() }
        assertEquals(300_000L, store.focus?.elapsedMillis(now.toInstant()))
        key(KeyEvent.KEYCODE_S)
        assertEquals(null, store.focus)
        assertEquals(3, store.items.size)
        assertEquals(3, store.today(day).size)
    }

    @Test fun taskMacroExpandsOnlyAtRunAndChecksAllTasksBeforeEarlierEffects() {
        val ui = compose.activity.launcher
        val store = ui.tasks.store
        val request = MacroStep(MacroKind.TASK, "Заказать воду {date} в {time}")
        val macro = Macro(name = "Поручение", steps = listOf(request, MacroStep(MacroKind.OPEN, "TASKS")))
        compose.runOnIdle {
            ui.dayClock = { java.time.ZonedDateTime.parse("2027-03-05T08:09:00+03:00") }
            assertEquals(null, ui.macros.store.save(macro))
        }
        searchTool("Поручение")
        // A fuzzy app or command match may precede a macro: open the named result, not the first row.
        compose.runOnIdle { ui.select(ui.results.filterIsInstance<Entry.Sequence>().single { it.id == macro.id }) }
        assertEquals(MacroPane.REVIEW, ui.macros.pane)
        assertEquals(0, store.items.size)
        key(KeyEvent.KEYCODE_R)
        assertEquals(Page.TASKS, ui.page)
        assertEquals("Заказать воду 05.03.2027 в 08:09", store.items.single().title)
        assertEquals(QueueId.INBOX, store.items.single().queueId)
        fun blocked(step: MacroStep, reason: String) {
            val sample = Macro(name = reason, steps = listOf(MacroStep(MacroKind.NOTE, "след"), request, step))
            assertEquals(null, ui.macros.store.save(sample))
            ui.home()
            ui.macros.run(sample.id)
            assertEquals(ui.macros.problem, true, reason in ui.macros.problem && "0/3" in ui.macros.problem)
            assertEquals(0, ui.shelf.matches(ToolKind.NOTE, "").size)
        }
        compose.runOnIdle {
            blocked(MacroStep(MacroKind.TASK, "я".repeat(503) + "{date}"), "512")
            assertEquals(1, store.items.size)
            repeat(498) { assertEquals(null, store.save(LocalTask("Пункт $it"))) }
            blocked(request, "места")
            assertEquals(499, store.items.size)
        }
    }

    @Test fun macroTemplateIsInertUntilOneHoldAndKeepsRunningAfterTheProfileChanges() {
        alarmAccess()
        val first = searchTool("macros")
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(Page.MACROS, first.page)
        screen("Macros")
        key(KeyEvent.KEYCODE_F)
        screen("MacroEditor")
        assertEquals(MacroPane.EDIT, first.macros.pane)
        assertEquals(0, first.macros.items.size)
        key(KeyEvent.KEYCODE_S)
        val macro = first.macros.items.single()
        assertEquals("Фокус", macro.name)
        assertEquals(false, first.hubTools.privateMode)
        assertEquals(LauncherProfile.HOME, first.profiles.active)
        assertEquals(0, ToolAlarms(compose.activity).active().size)
        screen("MacroReview")
        key(KeyEvent.KEYCODE_B)
        key(KeyEvent.KEYCODE_TAB)
        key(KeyEvent.KEYCODE_J)
        assertEquals(Page.HOME, first.page)
        assertEquals(HoldAction(HoldKind.MACRO, macro.id), first.holds[HoldSlot('J', true)])
        assertEquals(0, first.backup.current.keyCount)
        compose.activityRule.scenario.recreate()
        readyForHold()
        val ui = compose.activity.launcher
        assertEquals(macro, ui.macros.items.single())
        key(KeyEvent.KEYCODE_J, shift = true)
        assertEquals(Page.SEARCH, ui.page)
        key(KeyEvent.KEYCODE_ESCAPE)
        assertEquals(0, ToolAlarms(compose.activity).active().size)
        key(KeyEvent.KEYCODE_J, 450, shift = true)
        assertEquals(LauncherProfile.WORK, ui.profiles.active)
        assertEquals(true, ui.hubTools.privateMode)
        assertEquals(null, ui.holds[HoldSlot('J', true)])
        assertEquals(Page.SHELF, ui.page)
        assertEquals(ToolKind.NOTE, ui.shelf.kind)
        val alarm = ToolAlarms(compose.activity).active().single()
        assertEquals(true, alarm.timer && alarm.relative)
        assertEquals("Фокус", alarm.title)
        assertEquals(true, alarm.atMillis - System.currentTimeMillis() in 1_495_000L..1_500_000L)
    }

    @Test fun macroBuilderFromAFreeHoldSupportsImeOrderRenameAndExplicitRun() {
        actionFor(KeyEvent.KEYCODE_G)
        val ui = compose.activity.launcher
        key(KeyEvent.KEYCODE_B)
        key(KeyEvent.KEYCODE_ENTER)
        key(KeyEvent.KEYCODE_N)
        editor(EditorInfo.IME_ACTION_DONE)
        compose.onNode(hasSetTextAction()).performTextReplacement("  Дневник  ")
        key(KeyEvent.KEYCODE_ENTER)
        key(KeyEvent.KEYCODE_S)
        assertEquals(true, ui.macros.problem.isNotEmpty())
        key(KeyEvent.KEYCODE_A)
        screen("MacroActions")
        compose.onNodeWithText("Заметка").performClick()
        editor(EditorInfo.IME_ACTION_DONE)
        compose.onNode(hasSetTextAction()).performTextReplacement("Отметка {date} в {time}")
        screen("MacroNote")
        key(KeyEvent.KEYCODE_ENTER)
        key(KeyEvent.KEYCODE_A)
        key(KeyEvent.KEYCODE_J)
        key(KeyEvent.KEYCODE_ENTER)
        key(KeyEvent.KEYCODE_ENTER)
        compose.onNodeWithText("Поднять выше").performClick()
        assertEquals(listOf(MacroKind.MASK, MacroKind.NOTE), ui.macros.draft.steps.map { it.kind })
        key(KeyEvent.KEYCODE_S)
        val macro = ui.macros.items.single()
        assertEquals("Дневник", macro.name)
        assertEquals(Page.HOME, ui.page)
        assertEquals(macro.id, ui.holds[HoldSlot('G')]?.value)
        assertEquals(false, ui.hubTools.privateMode)
        searchTool("Отметка")
        assertEquals(false, ui.results.any { it is Entry.Sequence })
        searchTool("Дневник")
        assertEquals(true, ui.results.first() is Entry.Sequence)
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(MacroPane.REVIEW, ui.macros.pane)
        key(KeyEvent.KEYCODE_E)
        key(KeyEvent.KEYCODE_ENTER)
        compose.onNode(hasSetTextAction()).performTextReplacement("Запись")
        key(KeyEvent.KEYCODE_ENTER)
        key(KeyEvent.KEYCODE_S)
        assertEquals("Макрос · Запись", ui.power.label(ui.holds[HoldSlot('G')]))
        assertEquals(0, ui.shelf.matches(ToolKind.NOTE, "").size)
        compose.runOnIdle { ui.dayClock = { java.time.ZonedDateTime.parse("2027-01-02T03:04:00+03:00") } }
        key(KeyEvent.KEYCODE_R)
        assertEquals("Отметка 02.01.2027 в 03:04", ui.shelf.matches(ToolKind.NOTE, "").single().text)
        assertEquals(true, ui.hubTools.privateMode)
        key(KeyEvent.KEYCODE_G, 450)
        assertEquals(true, ui.hubTools.privateMode)
        assertEquals(2, ui.shelf.matches(ToolKind.NOTE, "").size)
        assertEquals(null, shadowOf(compose.activity).nextStartedActivity)
    }

    @Test fun macroPreflightNeverRequestsAccessChangesStateOrResumesFromALateGrant() {
        alarmAccess(granted = false)
        val activity = compose.activity
        val ui = activity.launcher
        val engine = ToolAlarms(activity)
        val macro = Macro(name = "Смена", steps = listOf(
            MacroStep(MacroKind.PROFILE, "CAR"), MacroStep(MacroKind.NOTE, "Пуск"),
            MacroStep(MacroKind.REMINDER, "15м Проверка"), MacroStep(MacroKind.TIMER, "30м"),
        ))
        compose.runOnIdle {
            assertEquals(null, ui.macros.store.save(macro))
            ui.holds.save(HoldSlot('Q'), HoldAction(HoldKind.MACRO, macro.id))
        }
        key(KeyEvent.KEYCODE_Q, 400)
        assertEquals(Page.MACROS, ui.page)
        assertEquals(true, "уведомления" in ui.macros.problem && "0/4" in ui.macros.problem)
        assertEquals(null, shadowOf(activity).lastRequestedPermission)
        assertEquals(null, shadowOf(activity).nextStartedActivity)
        alarmAccess(exact = false)
        key(KeyEvent.KEYCODE_R)
        assertEquals(true, "точные" in ui.macros.problem)
        screen("MacroAccess")
        alarmAccess()
        compose.runOnIdle { ui.alarms.permissionResult(true); ui.refreshPermissions() }
        assertEquals(0, engine.active().size)
        assertEquals(LauncherProfile.HOME, ui.profiles.active)
        assertEquals(0, ui.shelf.matches(ToolKind.NOTE, "").size)
        key(KeyEvent.KEYCODE_R)
        assertEquals(LauncherProfile.CAR, ui.profiles.active)
        assertEquals("Пуск", ui.shelf.matches(ToolKind.NOTE, "").single().text)
        assertEquals(listOf(false, true), engine.active().map { it.timer })
        assertEquals(true, engine.active().all { it.relative })
    }

    @Test fun macroCanPickAnAppButNeverFallsBackToHiddenOrPersonalTargets() {
        val pkg = "example.launch"
        installApps(pkg to "Zebra Notes")
        val activity = compose.activity
        val ui = activity.launcher
        compose.waitUntil(5_000) { compose.waitForIdle(); ui.allApps.any { it.packageName == pkg } }
        val app = ui.allApps.single { it.packageName == pkg }
        compose.runOnIdle { ui.showMacros() }
        key(KeyEvent.KEYCODE_N)
        compose.onNode(hasSetTextAction()).performTextReplacement("Дорога")
        key(KeyEvent.KEYCODE_ENTER)
        key(KeyEvent.KEYCODE_A)
        repeat(5) { key(KeyEvent.KEYCODE_J) }
        key(KeyEvent.KEYCODE_ENTER)
        key(KeyEvent.KEYCODE_F)
        compose.onNode(hasSetTextAction()).performTextReplacement("Zebra")
        key(KeyEvent.KEYCODE_ENTER)
        key(KeyEvent.KEYCODE_ENTER)
        key(KeyEvent.KEYCODE_A)
        compose.onNodeWithText("Заметка").performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("Еду")
        key(KeyEvent.KEYCODE_ENTER)
        key(KeyEvent.KEYCODE_S)
        val macro = ui.macros.items.single()
        assertEquals(MacroStep(MacroKind.APP, app.id), macro.steps.last())
        assertEquals(null, shadowOf(activity).nextStartedActivity)
        key(KeyEvent.KEYCODE_R)
        assertEquals(ui.macros.problem, pkg, shadowOf(activity).nextStartedActivity?.component?.packageName)
        compose.runOnIdle {
            val work = MacroStep(MacroKind.APP, "work:123:${app.id}")
            assertEquals(null, ui.macros.store.save(macro.copy(steps = macro.steps.dropLast(1) + work)))
            ui.macros.run(macro.id)
            assertEquals(true, "0/2" in ui.macros.problem)
            assertEquals(null, ui.macros.store.save(macro))
            ui.showLibrary(app)
            ui.library.act(LibraryAction.HIDE)
            ui.home()
            ui.macros.run(macro.id)
        }
        assertEquals(true, "0/2" in ui.macros.problem)
        assertEquals(1, ui.shelf.matches(ToolKind.NOTE, "").size)
        assertEquals(null, shadowOf(activity).nextStartedActivity)
    }

    @Test fun macroKeyReplacementAndDeleteAreConfirmedAndSharedSwitchesSurvive() {
        val activity = compose.activity
        val ui = activity.launcher
        val macro = Macro(name = "Сайт", steps = listOf(MacroStep(MacroKind.MASK),
            MacroStep(MacroKind.SITE, "https://example.org/page")))
        val home = HoldSlot('H')
        val shared = HoldSlot('F', true)
        val previous = HoldAction(HoldKind.NOTE)
        compose.runOnIdle {
            assertEquals(null, ui.macros.store.save(macro))
            ui.holds.save(home, previous)
            val work = HoldStore(activity, AppCatalog(activity), LauncherProfile.WORK)
            work.save(shared, HoldAction(HoldKind.MACRO, macro.id))
            ui.holds.save(shared, HoldAction(HoldKind.PROFILE, "NEXT"))
            ui.showMacros()
        }
        key(KeyEvent.KEYCODE_ENTER)
        key(KeyEvent.KEYCODE_B)
        key(KeyEvent.KEYCODE_F, shift = true)
        assertEquals(MacroPane.BIND, ui.macros.pane)
        assertEquals(HoldKind.PROFILE, ui.holds[shared]?.kind)
        key(KeyEvent.KEYCODE_H)
        assertEquals(MacroPane.REPLACE, ui.macros.pane)
        key(KeyEvent.KEYCODE_ESCAPE)
        assertEquals(previous, ui.holds[home])
        key(KeyEvent.KEYCODE_B)
        key(KeyEvent.KEYCODE_H)
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(null, shadowOf(activity).nextStartedActivity)
        key(KeyEvent.KEYCODE_H, 450)
        val intent = shadowOf(activity).nextStartedActivity
        assertEquals("https://example.org/page", intent.dataString)
        assertEquals(true, intent.hasCategory(Intent.CATEGORY_BROWSABLE))
        compose.runOnIdle { ui.showMacros() }
        key(KeyEvent.KEYCODE_ENTER)
        key(KeyEvent.KEYCODE_D)
        key(KeyEvent.KEYCODE_ESCAPE)
        assertEquals(macro.id, ui.holds[home]?.value)
        key(KeyEvent.KEYCODE_D)
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(0, MacroStore(activity).items.size)
        assertEquals(null, ui.holds[home])
        assertEquals(null, ui.holds.read(LauncherProfile.WORK)[shared])
        assertEquals(HoldKind.PROFILE, ui.holds[shared]?.kind)
    }

    @Test fun macroPickerBindsExistingByIdAndEditorDiscardsInvalidOrAbandonedChanges() {
        val ui = compose.activity.launcher
        val macro = Macro(name = "Личные дела", steps = listOf(MacroStep(MacroKind.MASK),
            MacroStep(MacroKind.SITE, "https://example.org")))
        compose.runOnIdle { assertEquals(null, ui.macros.store.save(macro)) }
        actionFor(KeyEvent.KEYCODE_Z, shift = true)
        key(KeyEvent.KEYCODE_B)
        screen("MacroBinding")
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(Page.HOME, ui.page)
        assertEquals(HoldAction(HoldKind.MACRO, macro.id), ui.holds[HoldSlot('Z', true)])
        assertEquals(false, ui.hubTools.privateMode)
        compose.runOnIdle { ui.showPreferences() }
        compose.runOnIdle { ui.prefs.options().first { it.label == "Макросы" }.activate() }
        assertEquals(Page.MACROS, ui.page)
        key(KeyEvent.KEYCODE_ENTER)
        key(KeyEvent.KEYCODE_E)
        compose.onNodeWithText("Сайт HTTPS").performClick()
        key(KeyEvent.KEYCODE_ENTER)
        for (bad in listOf("intent://bad", "http://example.org", "https://example.org/" + "a".repeat(2500))) {
            compose.onNode(hasSetTextAction()).performTextReplacement(bad)
            key(KeyEvent.KEYCODE_ENTER)
            assertEquals(MacroPane.VALUE, ui.macros.pane)
            assertEquals(true, ui.macros.problem.isNotEmpty())
        }
        compose.onNode(hasSetTextAction()).performTextReplacement("example.org/edited")
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals("https://example.org/edited", ui.macros.draft.steps.last().value)
        key(KeyEvent.KEYCODE_ENTER)
        compose.onNodeWithText("Убрать шаг").performClick()
        assertEquals(1, ui.macros.draft.steps.size)
        key(KeyEvent.KEYCODE_ESCAPE)
        assertEquals(MacroPane.DISCARD, ui.macros.pane)
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(macro, ui.macros.draft)
        assertEquals(macro, MacroStore(compose.activity).items.single())
        assertEquals(null, shadowOf(compose.activity).nextStartedActivity)
    }

    @Test fun macroLocalClockGapFullShelvesAndCalendarDenialBlockAllEarlierEffects() {
        alarmAccess()
        val activity = compose.activity
        val ui = activity.launcher
        val note = MacroStep(MacroKind.NOTE, "до")
        val mask = MacroStep(MacroKind.MASK)
        fun check(step: MacroStep, reason: String) = compose.runOnIdle {
            val macro = Macro(name = step.kind.name, steps = listOf(mask, note, step))
            assertEquals(null, ui.macros.store.save(macro))
            ui.home()
            ui.macros.run(macro.id)
            assertEquals(ui.macros.problem, true, reason in ui.macros.problem && "0/3" in ui.macros.problem)
            assertEquals(false, ui.hubTools.privateMode)
        }
        compose.runOnIdle {
            ui.dayClock = { java.time.ZonedDateTime.parse("2027-03-28T01:59:00+01:00[Europe/Berlin]") }
            shadowOf(activity.application).denyPermissions(android.Manifest.permission.READ_CALENDAR)
        }
        check(MacroStep(MacroKind.REMINDER, "02:30 Встреча"), "время")
        check(MacroStep(MacroKind.OPEN, "NEW_EVENT"), "календаря")
        assertEquals(null, shadowOf(activity).lastRequestedPermission)
        compose.runOnIdle { repeat(SHELF_CAPACITY - 1) { assertEquals(null, ui.shelf.saveNote("Запись $it")) } }
        check(note, "места")
        assertEquals(SHELF_CAPACITY - 1, ui.shelf.matches(ToolKind.NOTE, "").size)
        assertEquals(0, ToolAlarms(activity).active().size)
    }

    @Test fun sharedCycleAndDirectSwitchWorkOnBothLayersAndSurviveRecreation() {
        actionFor(KeyEvent.KEYCODE_P)
        key(KeyEvent.KEYCODE_P)
        screen("ProfileBinding")
        key(KeyEvent.KEYCODE_ENTER)
        val first = compose.activity.launcher
        assertEquals(HoldAction(HoldKind.PROFILE, "NEXT"), first.holds[HoldSlot('P')])
        key(KeyEvent.KEYCODE_P)
        assertEquals("p", first.query)
        key(KeyEvent.KEYCODE_ESCAPE)
        key(KeyEvent.KEYCODE_P, 400)
        assertEquals(LauncherProfile.WORK, first.profiles.active)
        actionFor(KeyEvent.KEYCODE_J, shift = true)
        key(KeyEvent.KEYCODE_P)
        repeat(2) { key(KeyEvent.KEYCODE_J) }
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals("HOME", first.holds[HoldSlot('J', true)]?.value)
        actionFor(KeyEvent.KEYCODE_J)
        key(KeyEvent.KEYCODE_N)
        compose.activityRule.scenario.recreate()
        readyForHold()
        val ui = compose.activity.launcher
        assertEquals(LauncherProfile.WORK, ui.profiles.active)
        assertEquals(HoldKind.NOTE, ui.holds[HoldSlot('J')]?.kind)
        key(KeyEvent.KEYCODE_J, 450, shift = true)
        assertEquals(LauncherProfile.HOME, ui.profiles.active)
        assertEquals(null, ui.holds[HoldSlot('J')])
        for (owner in listOf(LauncherProfile.WORK, LauncherProfile.CAR, LauncherProfile.WEEKEND, LauncherProfile.HOME)) {
            key(KeyEvent.KEYCODE_P, 400)
            assertEquals(owner, ui.profiles.active)
        }
        compose.runOnIdle { ui.holds.save(HoldSlot('H'), HoldAction(HoldKind.PROFILE, "PICK")) }
        key(KeyEvent.KEYCODE_H, 410)
        assertEquals(Page.PROFILES, ui.page)
        key(KeyEvent.KEYCODE_3)
        assertEquals(LauncherProfile.CAR, ui.profiles.active)
        screen("CarHome")
    }

    @Test fun scheduleEditorRespectsImeNightShiftAndManualOverrideUntilExplicitReenable() {
        val ui = compose.activity.launcher
        var now = java.time.ZonedDateTime.parse("2026-12-25T22:00:00+03:00[Europe/Moscow]")
        compose.runOnIdle { ui.dayClock = { now }; ui.search(); ui.changeQuery("profiles") }
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(Page.PROFILES, ui.page)
        screen("Profiles")
        key(KeyEvent.KEYCODE_J)
        key(KeyEvent.KEYCODE_R)
        compose.onNodeWithText("Список").assertIsDisplayed()
        screen("ProfileOptions")
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(ProfilePane.TIME, ui.profiles.menu.pane)
        key(KeyEvent.KEYCODE_1)
        key(KeyEvent.KEYCODE_ENTER)
        editor(EditorInfo.IME_ACTION_DONE)
        compose.onNodeWithContentDescription("Время профиля").performTextReplacement("24:00-28:00")
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(true, ui.profiles.menu.editing)
        assertEquals(false, ui.profiles.store.configured)
        compose.onNodeWithContentDescription("Время профиля").performTextReplacement("2200 0600")
        key(KeyEvent.KEYCODE_ENTER)
        screen("ProfileTime")
        key(KeyEvent.KEYCODE_S)
        assertEquals(false, ui.profiles.automatic)
        assertEquals(LauncherProfile.HOME, ui.profiles.active)
        val saved = checkNotNull(ui.profiles.store.rules[LauncherProfile.WORK]?.schedule)
        assertEquals("2345:1320:360", saved.encode())
        key(KeyEvent.KEYCODE_ESCAPE)
        key(KeyEvent.KEYCODE_A)
        assertEquals(LauncherProfile.WORK, ui.profiles.active)
        compose.runOnIdle {
            now = now.plusHours(7)
            ui.profiles.tick()
            assertEquals(LauncherProfile.WORK, ui.profiles.active)
            now = now.plusHours(1)
            ui.profiles.tick()
            assertEquals(LauncherProfile.HOME, ui.profiles.active)
            ui.holds.save(HoldSlot('P'), HoldAction(HoldKind.PROFILE, "NEXT"))
            ui.holds.save(HoldSlot('A'), HoldAction(HoldKind.PROFILE, "AUTO"))
        }
        key(KeyEvent.KEYCODE_P, 401)
        assertEquals(LauncherProfile.WORK, ui.profiles.active)
        assertEquals(false, ui.profiles.automatic)
        compose.runOnIdle { ui.profiles.tick() }
        assertEquals(LauncherProfile.WORK, ui.profiles.active)
        key(KeyEvent.KEYCODE_A, 412)
        assertEquals(true, ui.profiles.automatic)
        assertEquals(LauncherProfile.HOME, ui.profiles.active)
        assertEquals(null, shadowOf(compose.activity).lastRequestedPermission)
    }

    @Test fun profileInboxFiltersDashboardAndPeekWithoutRelaxingPrivacyOrChangingOtherViews() {
        val ui = compose.activity.launcher
        val alice = item("Аня", "Чат", "Встреча", ui.now, person = true)
        val other = item("Почта", "Письма", "Договор", ui.now)
        compose.runOnIdle {
            ui.hubTools.togglePrivacy()
            ui.updateHub(HubState(true, listOf(alice, other)))
            ui.showProfiles()
        }
        compose.onNodeWithContentDescription("Настроить · Работа").performClick()
        compose.onNodeWithText("Фильтр Hub").performClick()
        compose.onNodeWithText("Люди").performClick()
        key(KeyEvent.KEYCODE_ESCAPE)
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(LauncherProfile.WORK, ui.profiles.active)
        assertEquals(listOf(alice), ui.hubTools.homeItems)
        assertEquals(true, ui.hubTools.privateMode)
        key(KeyEvent.KEYCODE_SPACE)
        assertEquals(HubTab.PEOPLE, ui.hubTab)
        assertEquals(listOf(alice), ui.notices)
        compose.runOnIdle {
            ui.changeHubTab(HubTab.ALL)
            assertEquals(2, ui.notices.size)
            ui.home()
            ui.showHub()
            assertEquals(listOf(alice), ui.notices)
            ui.home()
            ui.profiles.manual(LauncherProfile.HOME)
            assertEquals(2, ui.hubTools.homeItems.size)
            assertEquals(true, ui.hubTools.privateMode)
        }
    }

    @Suppress("DEPRECATION") // Simulate the framework delivering a denied runtime permission.
    @Test fun connectionsAskOnlyFromExplicitControlsAndDenialDoesNotSaveARule() {
        val activity = compose.activity
        val ui = activity.launcher
        val audio = android.Manifest.permission.BLUETOOTH_CONNECT
        val fine = android.Manifest.permission.ACCESS_FINE_LOCATION
        shadowOf(activity.application).denyPermissions(audio, fine, android.Manifest.permission.ACCESS_COARSE_LOCATION)
        compose.runOnIdle { ui.showProfiles() }
        key(KeyEvent.KEYCODE_R)
        compose.onNodeWithText("Bluetooth").performClick()
        assertEquals(null, shadowOf(activity).lastRequestedPermission)
        screen("ProfileBluetooth")
        fun deny(permissions: Set<String>) {
            key(KeyEvent.KEYCODE_ENTER)
            val request = checkNotNull(shadowOf(activity).lastRequestedPermission)
            assertEquals(permissions, request.requestedPermissions.toSet())
            compose.runOnIdle {
                activity.onRequestPermissionsResult(request.requestCode, request.requestedPermissions,
                    IntArray(permissions.size) { android.content.pm.PackageManager.PERMISSION_DENIED })
            }
            assertEquals(false, ui.profiles.store.configured)
            assertEquals(false, ui.profiles.automatic)
            assertEquals(null, ui.profiles.wifi)
            assertEquals(true, ui.profiles.devices.isEmpty())
            key(KeyEvent.KEYCODE_ESCAPE)
        }
        deny(setOf(audio))
        if (BuildConfig.WEATHER_ENABLED) {
            compose.onNodeWithText("Wi-Fi").performClick()
            deny(setOf(android.Manifest.permission.ACCESS_COARSE_LOCATION, fine))
        } else compose.onNodeWithText("Wi-Fi").assertDoesNotExist()
    }

    @Test fun removingSharedSwitchRevealsOriginalWithoutErasingOnAutoRepeat() {
        val activity = compose.activity
        val ui = activity.launcher
        val slot = HoldSlot('A')
        val previous = HoldAction(HoldKind.NOTE)
        val switch = HoldAction(HoldKind.PROFILE, "NEXT")
        compose.runOnIdle {
            ui.holds.save(slot, previous)
            ui.holds.save(slot, switch)
            ui.showKeys()
            val t = SystemClock.uptimeMillis()
            for (repeat in 0..3) activity.dispatchKeyEvent(KeyEvent(t, t + repeat * 200L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL, repeat))
            activity.dispatchKeyEvent(KeyEvent(t, t + 670, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL, 0))
            assertEquals(previous, ui.holds[slot])
            ui.holds.save(slot, switch)
            ui.bind(HoldAction(HoldKind.EVENT))
            assertEquals(switch, ui.holds[slot])
        }
        key(KeyEvent.KEYCODE_A)
        key(KeyEvent.KEYCODE_ALT_LEFT)
        key(KeyEvent.KEYCODE_P)
        compose.onNodeWithText("Снять").performClick()
        compose.runOnIdle {
            assertEquals(previous, ui.holds[slot])
            assertEquals(Page.HOME, ui.page)
        }
    }

    @Test fun audioPickerLearnsOnlyChosenDeviceAndAutoReleasesOnAccessLoss() {
        val activity = compose.activity
        val ui = activity.launcher
        val bluetooth = checkNotNull(activity.getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter)
        val adapter = shadowOf(bluetooth)
        val permission = android.Manifest.permission.BLUETOOTH_CONNECT
        val proxyId = android.bluetooth.BluetoothProfile.A2DP
        val car = bluetooth.getRemoteDevice("02:00:00:00:00:37")
        val proxy = object : android.bluetooth.BluetoothProfile {
            override fun getConnectedDevices() = listOf(car)
            override fun getConnectionState(device: android.bluetooth.BluetoothDevice): Int = error("Unexpected query")
            override fun getDevicesMatchingConnectionStates(states: IntArray): List<android.bluetooth.BluetoothDevice> = error("Unexpected query")
        }
        compose.runOnIdle {
            shadowOf(activity.application).grantPermissions(permission)
            adapter.setState(android.bluetooth.BluetoothAdapter.STATE_ON)
            shadowOf(car).setName("Моя машина")
            adapter.setProfileProxy(proxyId, proxy)
            ui.showProfiles()
        }
        compose.onNodeWithContentDescription("Настроить · Автомобиль").performClick()
        compose.onNodeWithText("Bluetooth").performClick()
        compose.waitForIdle()
        assertEquals(false, ui.profiles.store.configured)
        compose.onNodeWithText("Моя машина").performClick()
        compose.runOnIdle {
            assertEquals(true, ui.profiles.store.configured)
            assertEquals(false, ui.profiles.automatic)
            assertEquals(false, adapter.hasActiveProfileProxy(proxyId))
            assertEquals(emptyMap<String, String>(), ui.profiles.devices)
            adapter.setProfileProxy(proxyId, proxy)
        }
        key(KeyEvent.KEYCODE_ESCAPE)
        key(KeyEvent.KEYCODE_A)
        compose.waitForIdle()
        assertEquals(LauncherProfile.CAR, ui.profiles.active)
        compose.runOnIdle {
            shadowOf(activity.application).denyPermissions(permission)
            ui.profiles.tick()
            assertEquals(LauncherProfile.HOME, ui.profiles.active)
            assertEquals(false, adapter.hasActiveProfileProxy(proxyId))
            assertEquals(true, ui.profiles.devices.isEmpty())
            assertEquals(null, shadowOf(activity).lastRequestedPermission)
        }
    }

    @Test fun automationWaitsForHomeAndNeverReroutesAKeyAlreadyDown() {
        val activity = compose.activity
        val ui = activity.launcher
        var now = java.time.ZonedDateTime.parse("2026-12-28T08:59:00+03:00[Europe/Moscow]")
        compose.runOnIdle {
            ui.dayClock = { now }
            ui.profiles.store.save(LauncherProfile.WORK, ProfileRule(ProfileSchedule(setOf(now.dayOfWeek), 540, 1080)))
            ui.profiles.enable()
            ui.holds.save(HoldSlot('T'), HoldAction(HoldKind.NOTE))
            val t = SystemClock.uptimeMillis()
            activity.dispatchKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_T, 0))
            now = now.plusMinutes(1)
            ui.profiles.tick()
            assertEquals(LauncherProfile.WORK, ui.profiles.active)
            activity.dispatchKeyEvent(KeyEvent(t, t + 440, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_T, 0))
            assertEquals(Page.HOME, ui.page)
            ui.search()
            ui.changeQuery("сохранённый ввод")
            now = now.plusHours(9)
            ui.profiles.tick()
            assertEquals(LauncherProfile.WORK, ui.profiles.active)
            assertEquals("сохранённый ввод", ui.query)
        }
        key(KeyEvent.KEYCODE_ESCAPE)
        compose.waitForIdle()
        assertEquals(LauncherProfile.HOME, ui.profiles.active)
    }

    @Test fun powerLayersAreIndependentIncludingShiftJAndSurviveRecreation() {
        actionFor(KeyEvent.KEYCODE_J, shift = true)
        screen("Power")
        key(KeyEvent.KEYCODE_N)
        actionFor(KeyEvent.KEYCODE_J)
        key(KeyEvent.KEYCODE_I)
        key(KeyEvent.KEYCODE_J)
        key(KeyEvent.KEYCODE_ENTER)
        compose.activityRule.scenario.recreate()
        readyForHold()
        val activity = compose.activity
        val ui = activity.launcher
        key(KeyEvent.KEYCODE_J, 450)
        assertEquals(Settings.ACTION_WIFI_SETTINGS, shadowOf(activity).nextStartedActivity.action)
        key(KeyEvent.KEYCODE_J, 450, shift = true)
        assertEquals(Page.SHELF, ui.page)
        assertEquals("", ui.shelf.draft)
        editor()
        key(KeyEvent.KEYCODE_ESCAPE)
        key(KeyEvent.KEYCODE_ESCAPE)
        key(KeyEvent.KEYCODE_ALT_LEFT)
        key(KeyEvent.KEYCODE_TAB)
        assertEquals(true, ui.shifted)
        repeat(9) { key(KeyEvent.KEYCODE_J, shift = true) }
        screen("ShiftLayer")
        assertEquals('J', ui.selectedLetter)
        key(KeyEvent.KEYCODE_DEL)
        assertEquals(null, ui.holds[HoldSlot('J', true)])
        assertEquals("WIFI", ui.holds[HoldSlot('J')]?.value)
    }

    @Test fun powerSiteRejectsNonHttpsAndDoesNotLaunchWhileEditing() {
        actionFor(KeyEvent.KEYCODE_F, shift = true)
        val activity = compose.activity
        val ui = activity.launcher
        key(KeyEvent.KEYCODE_W)
        editor(EditorInfo.IME_ACTION_DONE)
        compose.onNodeWithContentDescription("Адрес сайта").performTextReplacement("intent://unsafe")
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(true, ui.power.problem.isNotEmpty())
        assertEquals(null, ui.holds[HoldSlot('F', true)])
        compose.onNodeWithContentDescription("Адрес сайта").performTextReplacement("example.org/x?test=1")
        screen("PowerSite")
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(Page.HOME, ui.page)
        assertEquals(null, shadowOf(activity).nextStartedActivity)
        key(KeyEvent.KEYCODE_F, 430, shift = true)
        val target = shadowOf(activity).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, target.action)
        assertEquals("https://example.org/x?test=1", target.data.toString())
        assertEquals(true, target.hasCategory(Intent.CATEGORY_BROWSABLE))
    }

    @Test fun powerTimerStartsOnlyOnHoldAndCommandTakesItsArgumentFromAnEditor() {
        alarmAccess()
        val activity = compose.activity
        val engine = ToolAlarms(activity)
        actionFor(KeyEvent.KEYCODE_T)
        key(KeyEvent.KEYCODE_T)
        compose.onNodeWithContentDescription("Длительность и подпись").performTextReplacement("15м Чай")
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(true, engine.active().isEmpty())
        key(KeyEvent.KEYCODE_T, 450)
        assertEquals("Чай", engine.active().single().title)
        key(KeyEvent.KEYCODE_ESCAPE)
        actionFor(KeyEvent.KEYCODE_K, shift = true)
        key(KeyEvent.KEYCODE_C)
        key(KeyEvent.KEYCODE_J)
        key(KeyEvent.KEYCODE_ENTER)
        key(KeyEvent.KEYCODE_K, 450, shift = true)
        assertEquals("gh ", activity.launcher.query)
        editor(EditorInfo.IME_ACTION_SEARCH)
        assertEquals(null, shadowOf(activity).nextStartedActivity)
    }

    @Test fun powerContactRereadsThePhoneRowAndNeverSerializesOrSendsTheNumber() {
        val activity = compose.activity
        val ui = activity.launcher
        val app = activity.application
        val read = android.Manifest.permission.READ_CONTACTS
        compose.runOnIdle {
            shadowOf(app).grantPermissions(read)
            app.installPhoneStub().phone(53, "Алиса", "+7 900 123-45-67")
            ui.refreshPermissions()
        }
        actionFor(KeyEvent.KEYCODE_A)
        key(KeyEvent.KEYCODE_M)
        assertEquals(SearchTab.PEOPLE, ui.searchTab)
        compose.onNodeWithContentDescription("Запрос").performTextReplacement("Али")
        compose.waitUntil(5_000) { compose.waitForIdle(); ui.results.size == 1 }
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(Page.HOME, ui.page)
        assertEquals(0, ui.backup.current.keyCount)
        val saved = activity.getSharedPreferences("dashboard", 0).getString("holds", "").orEmpty()
        assertEquals(false, "Алиса" in saved || "123-45-67" in saved || "79001234567" in saved || "key-53" in saved)
        assertEquals(null, shadowOf(activity).nextStartedActivity)
        key(KeyEvent.KEYCODE_A, 340)
        compose.waitUntil(5_000) { compose.waitForIdle(); shadowOf(activity).peekNextStartedActivity() != null }
        val sms = shadowOf(activity).nextStartedActivity
        assertEquals(Intent.ACTION_SENDTO, sms.action)
        assertEquals("+79001234567", sms.data?.schemeSpecificPart)
        val reference = checkNotNull(ui.holds[HoldSlot('A')]).value
        compose.runOnIdle { app.installPhoneStub().phone(53, "Другой человек", "+7 900 123-45-67", contact = 77) }
        assertEquals(null, kotlinx.coroutines.runBlocking { activity.boundPhone(reference) })
        compose.runOnIdle { shadowOf(app).denyPermissions(read) }
        key(KeyEvent.KEYCODE_A, 340)
        assertEquals(null, shadowOf(activity).nextStartedActivity)
        assertEquals(null, shadowOf(activity).lastRequestedPermission)
    }

    @Test fun organizeAnAppFromSearchAndUseItsAliasHiddenListAndLaunchHistory() {
        installApps("example.private" to "Zebra Mail")
        val activity = compose.activity
        val ui = activity.launcher
        compose.waitUntil(5_000) { compose.waitForIdle(); ui.allApps.any { it.label == "Zebra Mail" } }
        searchTool("zebra")
        key(KeyEvent.KEYCODE_ALT_LEFT)
        key(KeyEvent.KEYCODE_L)
        assertEquals(Page.LIBRARY, ui.page)
        key(KeyEvent.KEYCODE_S)
        for ((keyCode, value) in listOf(KeyEvent.KEYCODE_N to "Письма", KeyEvent.KEYCODE_A to "Почта, письмецо",
            KeyEvent.KEYCODE_G to "Личное")) {
            key(keyCode)
            editor()
            compose.onNode(hasSetTextAction()).performTextReplacement(value)
            key(KeyEvent.KEYCODE_ENTER)
        }
        screen("LibraryApp")
        assertEquals("Личное", ui.library.folders.single().key)
        assertEquals(true, ui.library.target?.favorite)
        searchTool("письмецо")
        assertEquals("Письма", ui.results.single().title)
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals("example.private", shadowOf(activity).nextStartedActivity.component?.packageName)
        searchTool("library")
        key(KeyEvent.KEYCODE_ENTER)
        key(KeyEvent.KEYCODE_TAB)
        key(KeyEvent.KEYCODE_TAB)
        assertEquals(LibraryTab.RECENT, ui.library.tab)
        assertEquals("Письма", ui.library.rows.single().label)
        key(KeyEvent.KEYCODE_H)
        assertEquals(true, ui.library.rows.isEmpty())
        key(KeyEvent.KEYCODE_TAB)
        key(KeyEvent.KEYCODE_TAB)
        assertEquals(LibraryTab.HIDDEN, ui.library.tab)
        assertEquals("Письма", ui.library.rows.single().label)
        screen("LibraryHidden")
        searchTool("zebra")
        assertEquals(true, ui.results.none { it.title == "Письма" })
        searchTool("layout")
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(Page.LAYOUT, ui.page)
        screen("HomeBlocks")
        key(KeyEvent.KEYCODE_ESCAPE)
        assertEquals(Page.HOME, ui.page)
    }

    @Test fun workAndPersonalSlotsNeverFallThroughToAnotherCatalogEntry() {
        val id = "example.personal"
        installApps(id to "PersonalApp")
        val activity = compose.activity
        val ui = activity.launcher
        compose.waitUntil(5_000) { compose.waitForIdle(); ui.allApps.any { it.packageName == id } }
        searchTool("personalapp")
        key(KeyEvent.KEYCODE_ALT_LEFT)
        key(KeyEvent.KEYCODE_B)
        key(KeyEvent.KEYCODE_K, shift = true)
        val component = "$id/$id.Main"
        assertEquals(component, ui.bound('K', true)?.id)
        assertEquals(null, ui.bound('K'))
        compose.runOnIdle {
            ui.holds.save(HoldSlot('K'), HoldAction(HoldKind.APP, "work:888:$component"))
            ui.holds.save(HoldSlot('L'), HoldAction(HoldKind.SHORTCUT, "shortcut:$id/missing"))
        }
        key(KeyEvent.KEYCODE_K, 450)
        key(KeyEvent.KEYCODE_L, 450)
        assertEquals(null, shadowOf(activity).nextStartedActivity)
        key(KeyEvent.KEYCODE_K, 450, shift = true)
        assertEquals(id, shadowOf(activity).nextStartedActivity.component?.packageName)
    }

    @Test fun selectingAppForUnboundKeyPersistsAndLaunches() {
        val activity = compose.activity
        val appId = "example.local"
        val name = "$appId.Main"
        installApps(appId to "Local Mail")
        key(KeyEvent.KEYCODE_L, 450)
        compose.onNodeWithText("Удержание L").assertIsDisplayed()
        key(KeyEvent.KEYCODE_L)
        key(KeyEvent.KEYCODE_O)
        compose.waitUntil(5_000) {
            compose.onAllNodes(androidx.compose.ui.test.hasText("Local Mail")).fetchSemanticsNodes().isNotEmpty()
        }
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals("$appId/$name", AppCatalog(activity).bindings()['L'])
        key(KeyEvent.KEYCODE_L, 440)
        assertEquals(ComponentName(appId, name), shadowOf(activity).nextStartedActivity.component)
    }
}
