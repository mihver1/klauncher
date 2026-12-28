package dev.klauncher.update

import dev.klauncher.BuildConfig
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URISyntaxException
import java.net.URL
import java.security.DigestOutputStream
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

internal class GitHubFeed(
    private val currentVersion: String = BuildConfig.VERSION_NAME,
    private val open: (URL) -> HttpURLConnection = { it.openConnection() as HttpsURLConnection },
) : ReleaseFeed {
    override suspend fun latest(): Release? {
        val body = ByteArrayOutputStream()
        request("latest", body)
        try {
            val json = JSONTokener(body.toString(Charsets.UTF_8.name()))
            val release = JSONObject(json)
            if (json.nextClean() != '\u0000' || release.opt("draft") != false || release.opt("prerelease") != false) {
                invalid()
            }
            val tag = release.opt("tag_name") as? String ?: invalid()
            if (!tag.startsWith('v')) invalid()
            val version = tag.substring(1)
            if (!isNewer(version)) return null

            val assets = release.getJSONArray("assets")
            val asset = (0 until assets.length()).asSequence().map { assets.getJSONObject(it) }
                .singleOrNull { it.opt("name") == "KLauncher-$version-debug.apk" } ?: invalid()
            val digest = asset.opt("digest") as? String ?: invalid()
            if (asset.opt("state") != "uploaded" || !digest.startsWith("sha256:")) invalid()
            return Release(
                version, asset.integer("id"), asset.integer("size"), digest.removePrefix("sha256:"),
                notes = releaseNotes(release.opt("body") as? String),
            ).also { checkAsset(it) }
        } catch (_: JSONException) {
            invalid()
        }
    }

    // Android JSONObject.getLong would also accept strings and silently truncate fractions.
    private fun JSONObject.integer(key: String): Long = when (val number = opt(key)) {
        is Int -> number.toLong()
        is Long -> number
        else -> invalid()
    }

    private fun isNewer(version: String): Boolean {
        fun parts(value: String): List<Int> {
            val parts = value.split('.', limit = 4)
            if (parts.size != 3) invalid()
            return parts.map {
                val number = it.toIntOrNull() ?: invalid()
                if (number < 0 || number.toString() != it) invalid()
                number
            }
        }
        val remote = parts(version)
        val local = parts(currentVersion)
        for (i in remote.indices) if (remote[i] != local[i]) return remote[i] > local[i]
        return false
    }

    private fun checkAsset(release: Release) {
        if (release.assetId <= 0 || release.size !in 1..MAX_APK || !SHA256.matches(release.sha256)) invalid()
    }

    override suspend fun download(release: Release, destination: File) {
        // Metadata may have been restored after a restart or an intervening app update.
        checkAsset(release)
        if (!isNewer(release.version)) invalid()
        val digest = MessageDigest.getInstance("SHA-256")
        withContext(Dispatchers.IO) {
            try {
                DigestOutputStream(destination.outputStream(), digest).use { output ->
                    request("assets/${release.assetId}", output, release.size)
                }
            } catch (_: IOException) {
                throw UpdateError(UpdateIssue.STORAGE)
            }
        }
        if (digest.digest().joinToString("") { "%02x".format(it) } != release.sha256) invalid()
    }

    private suspend fun request(path: String, target: OutputStream, size: Long? = null) {
        withTimeoutOrNull(if (size == null) 30_000L else 180_000L) {
            try {
                runInterruptible(Dispatchers.IO) {
                    // Public GitHub releases need no credentials. Follow at most one signed CDN hop.
                    val redirect = transfer(URL("$API/$path"), target, size, api = true)
                    if (redirect != null) transfer(redirect, target, size, api = false)
                    Unit
                }
            } catch (_: IOException) {
                ensureActive()
                throw UpdateError(UpdateIssue.NETWORK)
            }
        } ?: throw UpdateError(UpdateIssue.NETWORK)
    }

    private fun CoroutineScope.transfer(url: URL, target: OutputStream, size: Long?, api: Boolean): URL? {
        ensureActive()
        val connection = open(url)
        try {
            connection.requestMethod = "GET"
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 10_000
            connection.readTimeout = 15_000
            connection.setRequestProperty("User-Agent", "KLauncher")
            connection.setRequestProperty("Accept-Encoding", "identity")
            connection.setRequestProperty("Accept", if (size == null) "application/vnd.github+json" else "application/octet-stream")
            if (api) connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            when (val status = connection.responseCode) {
                200 -> Unit
                301, 302, 303, 307, 308 -> {
                    if (size == null || !api) invalid()
                    return cdn(connection.getHeaderField("Location") ?: invalid())
                }
                401, 403, 404, 429 -> throw UpdateError(if (api) UpdateIssue.ACCESS else UpdateIssue.NETWORK)
                else -> throw UpdateError(if (status in 200..399) UpdateIssue.INVALID else UpdateIssue.NETWORK)
            }

            val length = connection.contentLengthLong.takeIf { it >= 0 }
            if (length != null && (length > (size ?: MAX_JSON) || size != null && length != size)) invalid()
            val expected = size ?: length
            val limit = expected ?: MAX_JSON
            connection.inputStream.use { input ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                var total = 0L
                while (true) {
                    ensureActive()
                    val count = input.read(buffer, 0, minOf(buffer.size.toLong(), limit - total + 1).toInt())
                    if (count == -1) break
                    total += count
                    if (total > limit) invalid()
                    try {
                        target.write(buffer, 0, count)
                    } catch (_: IOException) {
                        throw UpdateError(UpdateIssue.STORAGE)
                    }
                }
                if (expected != null && total != expected) invalid()
            }
            return null
        } finally {
            connection.disconnect()
        }
    }

    private fun cdn(location: String): URL {
        val uri = try {
            URI(location)
        } catch (_: URISyntaxException) {
            invalid()
        }
        if (!uri.scheme.equals("https", ignoreCase = true) || uri.host?.lowercase() !in CDN_HOSTS ||
            uri.rawUserInfo != null || uri.rawFragment != null || uri.port !in setOf(-1, 443)
        ) invalid()
        return uri.toURL()
    }

    private fun invalid(): Nothing = throw UpdateError(UpdateIssue.INVALID)

    private companion object {
        const val API = "https://api.github.com/repos/mihver1/klauncher/releases"
        const val MAX_JSON = 512L * 1024
        const val MAX_APK = 64L * 1024 * 1024
        val SHA256 = Regex("[0-9a-f]{64}")
        val CDN_HOSTS = setOf("release-assets.githubusercontent.com", "objects.githubusercontent.com")
    }
}
