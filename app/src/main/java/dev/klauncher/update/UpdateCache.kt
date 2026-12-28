package dev.klauncher.update

import android.content.Context
import androidx.core.content.edit
import dev.klauncher.BuildConfig
import java.io.File
import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** A catalog entry belongs to a single installed build. Do not persist expiring redirect URLs. */
internal class UpdateCache(context: Context) {
    val prefs = context.getSharedPreferences("update_settings", Context.MODE_PRIVATE)
    private val folder = File(context.cacheDir, "updates")
    val checkedAt: Long get() = if (prefs.getInt("base", -1) == BuildConfig.VERSION_CODE) {
        prefs.getLong("last", 0)
    } else 0

    fun restore(): Release? {
        if (checkedAt == 0L) return null
        val version = prefs.getString("version", null) ?: return null
        val digest = prefs.getString("digest", null) ?: return null
        val size = prefs.getLong("size", 0)
        val id = prefs.getLong("asset", 0)
        if (size !in 1L..64L * 1024 * 1024 || id <= 0 || !HEX.matches(digest)) return null
        return Release(version, id, size, digest, prefs.getString("notes", null).orEmpty().boundedNotes())
    }

    fun record(release: Release?, time: Long) {
        prefs.edit {
            putInt("base", BuildConfig.VERSION_CODE)
            putLong("attempt", time)
            putLong("last", time)
            putString("version", release?.version)
            putString("notes", release?.notes?.boundedNotes())
            putString("digest", release?.sha256)
            putLong("size", release?.size ?: 0)
            putLong("asset", release?.assetId ?: 0)
        }
    }

    fun file(release: Release): File {
        require(HEX.matches(release.sha256))
        return File(folder, "release-${release.sha256}.apk")
    }

    fun cached(release: Release) = file(release).let { it.isFile && it.length() == release.size }

    /** Publish a complete file only after both the transport and the Android package check pass. */
    suspend fun fetch(services: UpdateServices, release: Release) {
        val temp = try {
            if (!folder.isDirectory && !folder.mkdirs()) throw UpdateError(UpdateIssue.STORAGE)
            File.createTempFile("partial-", ".apk", folder)
        } catch (_: IOException) { throw UpdateError(UpdateIssue.STORAGE) }
        try {
            services.feed.download(release, temp)
            currentCoroutineContext().ensureActive()
            services.gate.validate(temp, release)
            currentCoroutineContext().ensureActive()
            if (!temp.renameTo(file(release))) throw UpdateError(UpdateIssue.STORAGE)
        } finally {
            temp.delete()
        }
    }

    fun discardExcept(keep: Release?) {
        val retained = keep?.let(::file)
        // A process kill can leave a partial behind. Do not touch a concurrent download.
        val cutoff = System.currentTimeMillis() - 86_400_000L
        folder.listFiles()?.forEach { file ->
            if (!file.isFile || file == retained) return@forEach
            if (file.name.matches(OWN_APK) || (file.name.matches(PARTIAL) && file.lastModified() < cutoff)) {
                file.delete()
            }
        }
    }

    private companion object {
        val HEX = Regex("[a-f0-9]{64}")
        val PARTIAL = Regex("partial-[0-9]+[.]apk")
        val OWN_APK = Regex("""release-[a-f0-9]{64}\.apk""")
    }
}
