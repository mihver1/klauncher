package dev.klauncher.update

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import java.io.File
import java.security.MessageDigest

internal class UpdateApkProvider : FileProvider()

internal class AndroidApkGate(context: Context) : ApkGate {
    private val app = context.applicationContext
    private val pm = app.packageManager

    @Suppress("DEPRECATION") // Int flags also work on Android 8–12.
    override fun validate(file: File, release: Release) = guarded(UpdateIssue.INVALID) {
        requireApk(file)
        require(release.size > 0 && file.length() == release.size)
        val digest = MessageDigest.getInstance("SHA-256")
        file.forEachBlock { bytes, count -> digest.update(bytes, 0, count) }
        require(digest.digest().joinToString("") { "%02x".format(it) } == release.sha256)

        val signing = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else PackageManager.GET_SIGNATURES
        val archive = requireNotNull(pm.getPackageArchiveInfo(file.absolutePath, signing or PackageManager.GET_PERMISSIONS))
        require(archive.packageName == app.packageName && archive.versionName == release.version)
        // Both variants share the package and key, but only weather requests network access.
        require(archive.requestedPermissions?.contains(Manifest.permission.INTERNET) == true)
        val installed = pm.getPackageInfo(app.packageName, signing)
        require(PackageInfoCompat.getLongVersionCode(archive) > PackageInfoCompat.getLongVersionCode(installed))
        require(archive.currentSigners() == installed.currentSigners())
    }

    @Suppress("DEPRECATION")
    private fun PackageInfo.currentSigners(): Set<Signature> {
        // Do not accept a historical certificate in place of a current signer.
        val current = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) signingInfo?.apkContentsSigners else signatures
        require(!current.isNullOrEmpty())
        return current.toSet()
    }

    override fun canInstall() = try {
        pm.canRequestPackageInstalls()
    } catch (_: SecurityException) { false }

    override fun requestPermission(activity: Activity) = guarded(UpdateIssue.INSTALL) {
        val self = Uri.fromParts("package", app.packageName, null)
        activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, self))
    }

    override fun launch(activity: Activity, file: File) = guarded(UpdateIssue.INSTALL) {
        check(canInstall())
        requireApk(file)
        val uri = FileProvider.getUriForFile(app, "${app.packageName}.updates", file)
        activity.startActivity(Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }

    private fun requireApk(file: File) {
        val expected = File(app.cacheDir.canonicalFile, "updates/${file.name}")
        require(file.extension == "apk" && file.canonicalFile == expected && file.isFile)
    }

    private inline fun guarded(issue: UpdateIssue, action: () -> Unit) {
        try { action() } catch (_: Exception) { throw UpdateError(issue) }
    }
}
