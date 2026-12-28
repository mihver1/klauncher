package dev.klauncher

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.CancellationSignal
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.Contacts
import android.provider.ContactsContract.Directory
import androidx.core.content.ContextCompat
import java.security.MessageDigest
import java.util.Base64
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

// The phone row identifies the result; different numbers can open the same contact.
internal data class PersonHit(val id: Long, val name: String, val number: String, val uri: Uri)

// Pin a phone row and check its owner on every use. Never persist a name, number or lookup URI.
internal fun PersonHit.reference(): String {
    val hash = MessageDigest.getInstance("SHA-256").digest(uri.toString().encodeToByteArray())
    return "$id:${Base64.getUrlEncoder().withoutPadding().encodeToString(hash)}"
}

internal suspend fun Context.boundPhone(reference: String): String? = withContext(Dispatchers.IO) {
    val id = reference.substringBefore(':').toLongOrNull() ?: return@withContext null
    if (id <= 0 || !contactsGranted()) return@withContext null
    val columns = arrayOf(Phone._ID, Phone.CONTACT_ID, Phone.LOOKUP_KEY, Phone.NUMBER)
    try {
        contentResolver.query(Phone.CONTENT_URI, columns, "${Phone._ID} = ?", arrayOf(id.toString()), null)?.use { row ->
            if (!row.moveToFirst() || row.getLong(0) != id) return@use null
            val uri = Contacts.getLookupUri(row.getLong(1), row.getString(2)) ?: return@use null
            val hit = PersonHit(id, "", row.getString(3).orEmpty(), uri)
            hit.number.takeIf { hit.reference() == reference && !row.moveToNext() }
        }
    } catch (_: RuntimeException) {
        null // Permission revoked or the phone row disappeared.
    }
}

internal fun Context.contactsGranted(): Boolean =
    ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

private const val MAX_RESULTS = 8
private const val MAX_CANDIDATES = 32
private val separators = Regex("""[^\p{L}\p{Nd}]+""")
private fun String.nameKey() = lowercase().replace('ё', 'е').replace(separators, " ").trim()

internal class ContactQuery private constructor(val filter: String, val byNumber: Boolean) {
    private val term = filter.removePrefix("+")
    private val words = term.split(' ')

    fun rank(name: String, number: String): Int? {
        val value = if (byNumber) number.filter(Char::isDigit) else name.nameKey()
        return when {
            value == term -> 0
            value.startsWith(term) -> 1
            !byNumber && words.all { " $it" in " $value" } -> 2
            term in value -> 3
            else -> null
        }
    }

    companion object {
        fun parse(input: String): ContactQuery? {
            if (input.length !in 2..128) return null
            if (input.all { it.isDigit() || it.isWhitespace() || it in "+-()." }) {
                val digits = input.filter(Char::isDigit)
                if (digits.length < 2) return null
                return ContactQuery(if (input.trimStart().startsWith('+')) "+$digits" else digits, true)
            }
            if (input.count(Char::isLetter) < 2) return null
            return ContactQuery(input.nameKey(), false)
        }
    }
}

private fun Context.readContacts(query: ContactQuery, signal: CancellationSignal): List<PersonHit> {
    // Ask only the current profile’s local directory, not remote or enterprise directories.
    val uri = Phone.CONTENT_FILTER_URI.buildUpon().appendPath(query.filter)
        .appendQueryParameter(ContactsContract.DIRECTORY_PARAM_KEY, Directory.DEFAULT.toString())
        .appendQueryParameter(ContactsContract.LIMIT_PARAM_KEY, MAX_CANDIDATES.toString())
        .appendQueryParameter(Phone.SEARCH_DISPLAY_NAME_KEY, (!query.byNumber).toString())
        .appendQueryParameter(Phone.SEARCH_PHONE_NUMBER_KEY, query.byNumber.toString())
        .build()
    val columns = arrayOf(Phone._ID, Phone.CONTACT_ID, Phone.LOOKUP_KEY, Phone.DISPLAY_NAME, Phone.NUMBER)
    val matches = mutableListOf<Pair<Int, PersonHit>>()
    contentResolver.query(uri, columns, null, null, null, signal)?.use { cursor ->
        // Some providers ignore the limit. Bound cursor work even for duplicates and invalid rows.
        var remaining = MAX_CANDIDATES
        while (remaining-- > 0 && cursor.moveToNext()) {
            signal.throwIfCanceled()
            val id = cursor.getLong(0)
            val contact = cursor.getLong(1)
            val key = cursor.getString(2)
            if (id <= 0 || contact <= 0 || key.isNullOrBlank()) continue
            val name = cursor.getString(3).orEmpty().trim()
            val number = cursor.getString(4).orEmpty().trim()
            if (number.none(Char::isDigit)) continue
            val rank = query.rank(name, number) ?: continue
            val lookup = Contacts.getLookupUri(contact, key) ?: continue
            matches += rank to PersonHit(id, name.ifEmpty { number }, number, lookup)
        }
    }
    return matches.sortedBy { it.first }.map { it.second }
        .distinctBy { it.uri to it.number.filter(Char::isDigit) }.take(MAX_RESULTS)
}

internal suspend fun Context.findContacts(query: String): List<PersonHit> = withContext(Dispatchers.IO) {
    val term = ContactQuery.parse(query) ?: return@withContext emptyList()
    if (!contactsGranted()) return@withContext emptyList()
    suspendCancellableCoroutine { request ->
        val signal = CancellationSignal()
        request.invokeOnCancellation { signal.cancel() }
        val hits = try {
            readContacts(term, signal)
        } catch (cancelled: CancellationException) {
            request.cancel(cancelled)
            return@suspendCancellableCoroutine
        } catch (_: RuntimeException) {
            emptyList() // Permission revoked, profile locked or contacts provider unavailable.
        }
        request.resume(if (contactsGranted()) hits else emptyList())
    }
}
