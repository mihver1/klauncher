package dev.klauncher

import android.content.Context
import android.content.Intent
import android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
import android.database.Cursor
import android.net.Uri
import android.os.CancellationSignal
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.core.content.edit
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

internal data class FoundFile(val uri: Uri, val name: String, val mime: String) {
    val parentLabel: String get() = DocumentsContract.getDocumentId(uri).substringAfter(':').substringBeforeLast('/')
}
internal data class FileListing(
    val files: List<FoundFile>,
    val truncated: Boolean = false,
    val unavailable: Boolean = false,
)

private const val AUTHORITY = "com.android.externalstorage.documents"
private const val MAX_FILES = 1500
private const val MAX_FOLDERS = 80
private const val MAX_ROWS = 3000 // Also cap invalid, duplicate and unsupported entries.
private const val MAX_ID = 4096
private val volume = Regex("[A-Za-z0-9_-]{1,64}")
private val mimeType = Regex("[A-Za-z0-9.+_-]+/[A-Za-z0-9.+_-]+")

private fun safeName(name: String) = name.length in 1..255 && name.isNotBlank() && name != "." && name != ".." &&
    name.none { it.isISOControl() || it in "/\\:" || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }

// Only the platform external-storage provider uses the volume:relative/path contract here.
// Require a specific subfolder, not a volume root, and reject noncanonical or decorated URIs.
private fun localTree(uri: Uri): Boolean {
    if (uri.authority != AUTHORITY || !DocumentsContract.isTreeUri(uri)) return false
    val id = DocumentsContract.getTreeDocumentId(uri)
    return id.length <= MAX_ID && volume.matches(id.substringBefore(':')) &&
        id.substringAfter(':', "").split('/').all(::safeName) &&
        uri == DocumentsContract.buildTreeDocumentUri(AUTHORITY, id)
}

private data class Metadata(val id: String, val name: String, val mime: String) {
    val directory get() = mime == Document.MIME_TYPE_DIR

    fun file(tree: Uri): FoundFile? {
        if (directory || name.trimEnd { it.isWhitespace() || it == '.' }.endsWith(".apk", ignoreCase = true) ||
            mime.equals("application/vnd.android.package-archive", ignoreCase = true)) return null
        return FoundFile(DocumentsContract.buildDocumentUriUsingTree(tree, id), name, mime)
    }
}

private fun Cursor.metadata(): Metadata? {
    val id = getString(getColumnIndexOrThrow(Document.COLUMN_DOCUMENT_ID)) ?: return null
    val name = getString(getColumnIndexOrThrow(Document.COLUMN_DISPLAY_NAME)) ?: return null
    val mime = getString(getColumnIndexOrThrow(Document.COLUMN_MIME_TYPE)) ?: return null
    if (id.length > MAX_ID || !safeName(name) || mime.length > 255 || !mimeType.matches(mime)) return null
    return Metadata(id, name, mime)
}

/** Store only the chosen tree. Never open file contents or send search terms to the provider. */
internal class FileSearch(context: Context) {
    private val prefs = context.getSharedPreferences("file_search", Context.MODE_PRIVATE)
    private val resolver = context.contentResolver
    val folder: Uri? get() = prefs.getString("tree", null)?.let(Uri::parse)?.takeIf(::localTree)
    val label: String get() = folder?.let { DocumentsContract.getTreeDocumentId(it).substringAfter(':').substringAfterLast('/') }
        ?: "Папка не выбрана"

    private fun granted(tree: Uri) = resolver.persistedUriPermissions.any { it.uri == tree && it.isReadPermission }

    private fun release(tree: Uri) {
        try {
            resolver.releasePersistableUriPermission(tree, FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: RuntimeException) {
            // The user or the system may already have revoked access.
        }
    }

    /** Run on IO. Accept only a tree returned by ACTION_OPEN_DOCUMENT_TREE. */
    fun connect(uri: Uri): Boolean {
        if (!localTree(uri)) return false
        val old = folder
        try {
            resolver.takePersistableUriPermission(uri, FLAG_GRANT_READ_URI_PERMISSION)
            val root = DocumentsContract.getTreeDocumentId(uri)
            check(document(uri, root)?.directory == true && granted(uri))
        } catch (_: Exception) {
            if (uri != old) release(uri)
            return false
        }
        prefs.edit { putString("tree", uri.toString()) }
        if (old != null && old != uri) release(old)
        return true
    }

    fun disconnect() {
        val old = folder
        prefs.edit { remove("tree") }
        if (old != null) release(old)
    }

    private inline fun <T> query(uri: Uri, signal: CancellationSignal? = null, read: (Cursor) -> T): T {
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)
        return checkNotNull(resolver.query(uri, columns, null, null, null, signal)).use { cursor ->
            check(!cursor.extras.containsKey(DocumentsContract.EXTRA_ERROR))
            check(!cursor.extras.getBoolean(DocumentsContract.EXTRA_LOADING))
            read(cursor)
        }
    }

    private fun document(tree: Uri, id: String): Metadata? =
        query(DocumentsContract.buildDocumentUriUsingTree(tree, id)) { cursor ->
            if (!cursor.moveToFirst()) return@query null
            cursor.metadata()?.takeIf { it.id == id && !cursor.moveToNext() }
        }

    suspend fun list(): FileListing = withContext(Dispatchers.IO) {
        val tree = folder ?: return@withContext FileListing(emptyList())
        suspendCancellableCoroutine { request ->
            val signal = CancellationSignal()
            request.invokeOnCancellation { signal.cancel() }
            val listing = try {
                check(granted(tree))
                val result = scan(tree, signal)
                check(folder == tree && granted(tree))
                result
            } catch (cancelled: CancellationException) {
                request.cancel(cancelled)
                return@suspendCancellableCoroutine
            } catch (_: Exception) {
                FileListing(emptyList(), unavailable = true)
            }
            request.resume(listing)
        }
    }

    private fun scan(tree: Uri, signal: CancellationSignal): FileListing {
        val root = DocumentsContract.getTreeDocumentId(tree)
        val pending = ArrayDeque<String>().apply { add(root) }
        val seen = hashSetOf(root)
        val files = mutableListOf<FoundFile>()
        var folders = 1
        var remaining = MAX_ROWS
        var truncated = false
        while (pending.isNotEmpty()) {
            signal.throwIfCanceled()
            val parent = pending.removeFirst()
            val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent)
            query(uri, signal) { cursor ->
                while (cursor.moveToNext()) {
                    signal.throwIfCanceled()
                    if (remaining-- == 0) return FileListing(files, truncated = true)
                    val row = cursor.metadata() ?: continue
                    // Never trust a row for a sibling tree, an ancestor or even a skipped level.
                    if (row.id != "$parent/${row.name}" || !seen.add(row.id)) continue
                    if (row.directory) {
                        if (folders == MAX_FOLDERS) truncated = true else {
                            folders++
                            pending.add(row.id)
                        }
                    } else {
                        val file = row.file(tree) ?: continue
                        if (files.size == MAX_FILES) return FileListing(files, truncated = true)
                        files.add(file)
                    }
                }
            }
        }
        return FileListing(files, truncated)
    }

    /** Run on IO. Rebuild the canonical URI and re-read metadata in case the file changed. */
    fun view(file: FoundFile): Intent? {
        val tree = folder ?: return null
        return try {
            val root = DocumentsContract.getTreeDocumentId(tree)
            val id = DocumentsContract.getDocumentId(file.uri)
            if (id.length > MAX_ID || !id.startsWith("$root/") || !id.removePrefix("$root/").split('/').all(::safeName) ||
                file.uri != DocumentsContract.buildDocumentUriUsingTree(tree, id) || !granted(tree)) return null
            val row = document(tree, id) ?: return null
            if (row.name != id.substringAfterLast('/') || row.file(tree) != file || folder != tree || !granted(tree)) return null
            Intent(Intent.ACTION_VIEW).setDataAndType(file.uri, file.mime).addFlags(FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Exception) {
            null
        }
    }
}
