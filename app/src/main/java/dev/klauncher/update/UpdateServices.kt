package dev.klauncher.update

import android.app.Activity
import java.io.File

internal data class Release(
    val version: String, val assetId: Long, val size: Long, val sha256: String, val notes: String = "",
)

private const val NOTES_LIMIT = 1800

internal fun String.boundedNotes(): String = if (length <= NOTES_LIMIT) this else
    take(NOTES_LIMIT - 1).trimEnd { it.isHighSurrogate() || it.isWhitespace() } + "…"

internal enum class UpdateIssue(val message: String) {
    ACCESS("Релиз недоступен. Попробуй позже или открой его на GitHub."),
    NETWORK("Нет ответа от GitHub. Проверь сеть и повтори позже."),
    INVALID("Не удалось проверить релиз или файл APK. Установка отменена."),
    STORAGE("Не удалось сохранить файл. Проверь свободное место."),
    INSTALL("Не удалось открыть установщик Android. Можно скачать APK со страницы релиза."),
}

internal class UpdateError(val issue: UpdateIssue) : Exception(issue.message)

/** All file and network operations run off the main thread. */
internal interface ReleaseFeed {
    suspend fun latest(): Release?
    suspend fun download(release: Release, destination: File)
}

internal interface ApkGate {
    fun validate(file: File, release: Release)
    fun canInstall(): Boolean
    fun requestPermission(activity: Activity)
    fun launch(activity: Activity, file: File)
}

internal class UpdateServices(val feed: ReleaseFeed, val gate: ApkGate)
