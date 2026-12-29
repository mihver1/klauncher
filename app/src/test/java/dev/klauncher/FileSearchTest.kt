package dev.klauncher

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FileSearchTest {
    private val authority = "com.android.externalstorage.documents"
    private val root = "primary:Documents/Планы"
    private val tree = DocumentsContract.buildTreeDocumentUri(authority, root)
    private val directory = Document.MIME_TYPE_DIR
    private val apkMime = "application/vnd.android.package-archive"
    private lateinit var app: Application
    private lateinit var provider: Storage
    private lateinit var search: FileSearch
    private val grants get() = app.contentResolver.persistedUriPermissions

    @Before fun setup() {
        app = RuntimeEnvironment.getApplication()
        provider = Storage()
        provider.attachInfo(app, ProviderInfo().apply {
            authority = this@FileSearchTest.authority
            exported = true
        })
        ShadowContentResolver.registerProviderInternal(authority, provider)
        provider.docs[root] = listOf(Row(root, "Планы", directory))
        search = FileSearch(app)
    }

    private fun uri(id: String) = DocumentsContract.buildDocumentUriUsingTree(tree, id)
    private fun file(id: String) = FoundFile(uri(id), id.substringAfterLast('/'), "text/plain")
    private fun revoke() = app.contentResolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)

    @Test fun onlyLocalNamedTreesArePersistedAndFailedReplacementKeepsTheOldReadGrant() = runBlocking {
        assertEquals(FileListing(emptyList()), search.list())
        assertTrue(search.connect(tree))
        assertEquals("Планы", search.label)
        assertEquals(tree, FileSearch(app).folder)
        assertTrue(grants.single().isReadPermission)
        assertFalse(grants.single().isWritePermission)
        val calls = provider.queries.size
        for (invalid in listOf(
            Uri.parse("file:///Documents/Планы"), DocumentsContract.buildTreeDocumentUri("other.documents", root),
            DocumentsContract.buildTreeDocumentUri(authority, "primary:"),
            DocumentsContract.buildTreeDocumentUri(authority, "$root/../секрет"),
            uri(root), tree.buildUpon().appendQueryParameter("x", "1").build(),
        )) assertFalse(search.connect(invalid))
        assertEquals(calls, provider.queries.size)
        val next = "A1B2-C3D4:USB"
        val other = DocumentsContract.buildTreeDocumentUri(authority, next)
        provider.docs[next] = listOf(Row(next, "USB")) // Regular file, not a tree.
        assertFalse(search.connect(other))
        provider.docs[next] = listOf(Row(root, "Планы", directory)) // Wrong document ID.
        assertFalse(search.connect(other))
        provider.beforeQuery = { throw SecurityException() }
        assertFalse(search.connect(other))
        assertEquals(tree, search.folder)
        assertEquals(tree, grants.single().uri)
        provider.beforeQuery = {}
        provider.docs[next] = listOf(Row(next, "USB", directory))
        assertTrue(search.connect(other))
        assertEquals(other, grants.single().uri)
        assertEquals(other, search.folder)
        search.disconnect()
        assertTrue(grants.isEmpty())
        assertNull(FileSearch(app).folder)
    }

    @Test fun nestedListingReadsOnlyMetadataOnIoAndNeverReusesCachedNames() = runBlocking {
        val sub = "$root/Работа"
        val doc = "$sub/Чек #1.txt"
        provider.children[root] = listOf(Row(sub, "Работа", directory), Row("$root/a.txt", "a.txt"))
        provider.children[sub] = listOf(Row(doc, "Чек #1.txt"))
        assertTrue(search.connect(tree))
        assertEquals(FileListing(listOf(file("$root/a.txt"), file(doc))), search.list())
        assertEquals(listOf(root, sub), provider.scanned)
        assertFalse(provider.scannedOnMain)
        assertTrue(provider.cursors.all { it.isClosed })
        provider.children.clear()
        assertEquals(FileListing(emptyList()), search.list())
    }

    @Test fun invalidRowsSiblingsCyclesAndInstallersAreNotSearchable() = runBlocking {
        val valid = Row("$root/a.txt", "a.txt")
        provider.children[root] = listOf(
            Row(root, "Планы", directory), Row("${root}2/secret", "secret"),
            Row("$root/../secret", "../secret"), Row("$root/other/x", "x"),
            Row("$root/..", "..", directory), Row("$root/a", "a", directory),
            Row("$root/hidden.apk", "safe.txt"), Row("$root/X.ApK ", "X.ApK "),
            Row("$root/y.bin", "y.bin", apkMime.uppercase()), Row("$root/z", "z", "*/*"),
            Row("$root/exe", "exe", "$apkMime;v=1"), Row("$root/p", "p", null),
            Row(null, "item"), Row("$root/x", null), Row("$root/a\nb", "a\nb"), valid, valid,
        )
        provider.children["$root/a"] = listOf(Row(root, "Планы", directory))
        assertTrue(search.connect(tree))
        assertEquals(FileListing(listOf(file("$root/a.txt"))), search.list())
        assertEquals(listOf(root, "$root/a"), provider.scanned)
    }

    @Test fun viewerValidatesCanonicalTreeAndCurrentMetadataAndGrantsOneFileReadOnly() {
        val id = "$root/a.txt"
        val row = Row(id, "a.txt")
        val hit = file(id)
        provider.docs[id] = listOf(row)
        assertTrue(search.connect(tree))
        val intent = checkNotNull(search.view(hit))
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals(hit.uri, intent.data)
        assertEquals("text/plain", intent.type)
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, intent.flags)
        assertNull(intent.component)
        assertNull(intent.selector)
        val calls = provider.queries.size
        for (invalid in listOf(
            file("${root}2/a.txt"), file("$root/../a.txt"), file("$root//a.txt"),
            hit.copy(uri = DocumentsContract.buildDocumentUri(authority, id)),
            hit.copy(uri = hit.uri.buildUpon().fragment("x").build()),
            hit.copy(uri = Uri.parse("file:///a.txt")),
            hit.copy(uri = hit.uri.buildUpon().authority("other.documents").build()),
        )) assertNull(search.view(invalid))
        assertEquals(calls, provider.queries.size)
        assertNull(search.view(hit.copy(name = "not it")))
        assertNull(search.view(hit.copy(mime = "video/mp4")))
        provider.docs[id] = listOf(row.copy(mime = apkMime))
        assertNull(search.view(hit))
        assertNull(search.view(hit.copy(mime = apkMime)))
        provider.docs["$root/z.APK"] = listOf(Row("$root/z.APK", "z.APK"))
        assertNull(search.view(file("$root/z.APK")))
        provider.docs[id] = listOf(row, row)
        assertNull(search.view(hit))
        provider.docs[id] = emptyList()
        assertNull(search.view(hit))
        provider.docs[id] = listOf(row)
        provider.beforeQuery = { revoke() }
        assertNull(search.view(hit))
        assertTrue(provider.cursors.all { it.isClosed })
    }

    @Test fun revokedGrantAndProviderFailureNeverPublishPartialResults() = runBlocking {
        val sub = "$root/dir"
        provider.children[root] = listOf(Row("$root/a.txt", "a.txt"), Row(sub, "dir", directory))
        assertTrue(search.connect(tree))
        val unavailable = FileListing(emptyList(), unavailable = true)
        provider.extras = Bundle().apply { putBoolean(DocumentsContract.EXTRA_LOADING, true) }
        assertEquals(unavailable, search.list())
        provider.extras = Bundle().apply { putString(DocumentsContract.EXTRA_ERROR, "offline") }
        assertEquals(unavailable, search.list())
        provider.extras = Bundle.EMPTY
        provider.beforeQuery = { if (it == sub) throw IllegalStateException() }
        assertEquals(unavailable, search.list())
        provider.beforeQuery = { if (it == sub) revoke() }
        assertEquals(unavailable, search.list())
        val calls = provider.queries.size
        assertEquals(unavailable, search.list())
        assertNull(search.view(file("$root/a.txt")))
        assertEquals(calls, provider.queries.size)
        assertEquals(tree, search.folder)
        assertTrue(provider.cursors.all { it.isClosed })
    }

    @Test fun traversalIsBoundedEvenForMalformedOrDuplicateRows() = runBlocking {
        assertTrue(search.connect(tree))
        provider.children[root] = List(1501) { Row("$root/$it", "$it") }
        val files = search.list()
        assertTrue(files.truncated)
        assertEquals(1500, files.files.size)
        provider.scanned.clear()
        provider.children[root] = List(90) { Row("$root/$it", "$it", directory) }
        assertTrue(search.list().truncated)
        assertEquals(80, provider.scanned.size)
        provider.children[root] = List(3000) { Row(null, "bad") } + Row("$root/late", "late")
        assertEquals(FileListing(emptyList(), truncated = true), search.list())
        assertTrue(provider.cursors.all { it.isClosed })
    }

    @Test fun cancelledListingCancelsTheProviderRequest() = runBlocking {
        assertTrue(search.connect(tree))
        val scan = async(start = CoroutineStart.LAZY) { search.list() }
        provider.beforeQuery = { scan.cancel() }
        scan.join()
        assertTrue(scan.isCancelled)
        assertTrue(requireNotNull(provider.signal).isCanceled)
    }

    internal data class Row(val id: String?, val name: String?, val mime: String? = "text/plain")

    internal class Storage : ContentProvider() {
        val docs = mutableMapOf<String, List<Row>>()
        val children = mutableMapOf<String, List<Row>>()
        val queries = mutableListOf<Uri>()
        val scanned = mutableListOf<String>()
        val cursors = mutableListOf<MatrixCursor>()
        var beforeQuery: (String) -> Unit = {}
        var extras: Bundle = Bundle.EMPTY
        var signal: CancellationSignal? = null
        var scannedOnMain = false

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
            assertNull(selection)
            assertNull(args)
            val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)
            assertEquals(columns.toList(), projection?.toList())
            queries.add(uri)
            val id = DocumentsContract.getDocumentId(uri)
            beforeQuery(id)
            val rows = if (uri.lastPathSegment == "children") {
                scanned.add(id)
                if (Thread.currentThread() == Looper.getMainLooper().thread) scannedOnMain = true
                children[id]
            } else docs[id]
            return MatrixCursor(columns).apply {
                setExtras(this@Storage.extras)
                rows.orEmpty().forEach { addRow(arrayOf(it.id, it.name, it.mime)) }
                cursors.add(this)
            }
        }
    }
}
