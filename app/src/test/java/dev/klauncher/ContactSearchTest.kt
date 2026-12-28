package dev.klauncher

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.CancellationSignal
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.Contacts
import android.provider.ContactsContract.Directory
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

class ContactQueryTest {
    @Test fun namesFoldCaseAndYoAndPreferExactThenPrefixThenWordThenSubstring() {
        val anna = requireNotNull(ContactQuery.parse("  ANn  "))
        assertEquals(0, anna.rank("Ann", ""))
        assertEquals(1, anna.rank("Anna", ""))
        assertEquals(2, anna.rank("Mary-Ann", ""))
        assertEquals(3, anna.rank("Joanna", ""))
        assertNull(anna.rank("Andy", ""))
        val query = requireNotNull(ContactQuery.parse("елк Але"))
        assertEquals(2, query.rank("Алёна Ёлкина", ""))
        assertNull(query.rank("Алёна Иванова", ""))
    }

    @Test fun numberedSearchIgnoresPhoneFormattingButNotUnrelatedDigitsInNames() {
        val query = requireNotNull(ContactQuery.parse("  +7 (999) 12-34  "))
        assertEquals("+79991234", query.filter)
        assertEquals(0, query.rank("", "+7 999 12 34"))
        assertNull(query.rank("79991234", "+7 888 12 34"))
        assertEquals(3, requireNotNull(ContactQuery.parse("12 34")).rank("", "+7 999 12-34"))
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ContactSearchTest {
    private lateinit var app: Application
    private lateinit var provider: PhoneStub

    @Before fun setUp() {
        app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
        provider = app.installPhoneStub()
    }

    @Test fun broadQueriesAndMissingPermissionNeverTouchProvider() = runBlocking {
        assertTrue(app.contactsGranted())
        for (input in listOf("", "  ", "-", " +7 ", " И. ", "A", "...", "x".repeat(129))) {
            assertTrue(app.findContacts(input).isEmpty())
        }
        shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS)
        assertFalse(app.contactsGranted())
        assertTrue(app.findContacts("Alice").isEmpty())
        assertNull(provider.uri)
    }

    @Test fun localNameFilterKeepsDistinctNumbersAndBuildsContactLookupUris() = runBlocking {
        provider.phone(11, "  Алёна Ёлкина  ", " +7 (900) 123-45-67 ", 5)
        provider.phone(12, "Алёна Ёлкина", "+7 900 1234567", 5)
        provider.phone(13, "Алёна Ёлкина", "222-33", 5)
        provider.phone(14, "Александр", "123")
        provider.phone(15, "Алёна", "555")
        provider.phone(16, "Алёна", null)
        provider.phone(17, "Алёна", "777", key = null)
        val hits = app.findContacts("АЛЕНА")
        assertEquals(listOf(15L, 11L, 13L), hits.map { it.id })
        val lookup = requireNotNull(Contacts.getLookupUri(5, "key-5"))
        assertEquals(PersonHit(11, "Алёна Ёлкина", "+7 (900) 123-45-67", lookup), hits[1])
        assertEquals(hits[1].uri, hits[2].uri)
        val uri = requireNotNull(provider.uri)
        val filter = Phone.CONTENT_FILTER_URI.buildUpon().appendPath("алена").build()
        assertEquals(filter, uri.buildUpon().clearQuery().build())
        assertEquals(Directory.DEFAULT.toString(), uri.getQueryParameter(ContactsContract.DIRECTORY_PARAM_KEY))
        assertEquals("false", uri.getQueryParameter(Phone.SEARCH_PHONE_NUMBER_KEY))
        assertTrue(requireNotNull(provider.cursor).isClosed)
    }

    @Test fun numericFilterMatchesFormattedPhonesWithNoName() = runBlocking {
        provider.phone(1, null, "+1 555-1234")
        provider.phone(2, "1555", "212-0000")
        val hit = app.findContacts("+1 (555)").single()
        assertEquals("+1 555-1234", hit.name)
        val uri = requireNotNull(provider.uri)
        assertEquals("+1555", uri.lastPathSegment)
        assertEquals("false", uri.getQueryParameter(Phone.SEARCH_DISPLAY_NAME_KEY))
        assertEquals(Directory.DEFAULT.toString(), uri.getQueryParameter(ContactsContract.DIRECTORY_PARAM_KEY))
    }

    @Test fun boundsResultsAndCursorWorkEvenWhenProviderIgnoresLimit() = runBlocking {
        for (id in 1L..32L) provider.phone(id, "Alice $id", "555$id")
        provider.phone(33, "Alice", "55533") // A better match, but past the requested limit.
        assertEquals((1L..8L).toList(), app.findContacts("Alice").map { it.id })
        assertEquals("32", provider.uri?.getQueryParameter(ContactsContract.LIMIT_PARAM_KEY))
    }

    @Test fun providerErrorsAndPermissionLostDuringReadDoNotLeakResults() = runBlocking {
        provider.phone(1, "Alice", "555")
        provider.beforeQuery = { throw SecurityException() }
        assertTrue(app.findContacts("Alice").isEmpty())
        provider.beforeQuery = { throw IllegalStateException() }
        assertTrue(app.findContacts("Alice").isEmpty())
        provider.beforeQuery = { shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS) }
        assertTrue(app.findContacts("Alice").isEmpty())
        assertTrue(requireNotNull(provider.cursor).isClosed)
    }

    @Test fun supersededSearchCancelsProviderQuery() = runBlocking {
        val search = async(start = CoroutineStart.LAZY) { app.findContacts("Alice") }
        provider.beforeQuery = { search.cancel() }
        search.join()
        assertTrue(search.isCancelled)
        assertTrue(requireNotNull(provider.signal).isCanceled)
    }
}

internal fun Application.installPhoneStub() = PhoneStub().apply {
    attachInfo(this@installPhoneStub, ProviderInfo().apply {
        authority = ContactsContract.AUTHORITY
        exported = true
    })
    ShadowContentResolver.registerProviderInternal(ContactsContract.AUTHORITY, this)
}

// Intentionally return even unrelated rows to exercise local checks, deduplication and limits.
internal class PhoneStub : ContentProvider() {
    private val rows = mutableListOf<Map<String, Any?>>()
    var beforeQuery: (() -> Unit)? = null
    var uri: Uri? = null
    var cursor: MatrixCursor? = null
    var signal: CancellationSignal? = null

    fun phone(id: Long, name: String?, number: String?, contact: Long = id, key: String? = "key-$contact") {
        rows += mapOf(Phone._ID to id, Phone.CONTACT_ID to contact, Phone.LOOKUP_KEY to key,
            Phone.DISPLAY_NAME to name, Phone.NUMBER to number)
    }

    override fun onCreate() = true
    override fun getType(uri: Uri) = null
    override fun insert(uri: Uri, values: ContentValues?) = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0

    override fun query(
        uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?,
        cancellationSignal: CancellationSignal?,
    ): Cursor {
        signal = cancellationSignal
        return query(uri, projection, selection, args, sort)
    }

    override fun query(
        uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?,
    ): Cursor {
        this.uri = uri
        beforeQuery?.invoke()
        return MatrixCursor(requireNotNull(projection)).apply {
            for (row in rows) addRow(columnNames.map(row::getValue))
            cursor = this
        }
    }
}
