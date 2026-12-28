package dev.klauncher.update

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
internal class AndroidApkGateTest {
    private val app = RuntimeEnvironment.getApplication()
    private val pm = shadowOf(app.packageManager)
    private val installed = requireNotNull(pm.getInternalMutablePackageInfo(app.packageName))
    private val archive = PackageInfo()
    private val gate = AndroidApkGate(app)
    private val first = Signature(byteArrayOf(1))
    private val second = Signature(byteArrayOf(2))
    private val release = Release("1.2.3", 9L, 3L,
        "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad") // SHA-256 of abc
    private val apk = File(app.cacheDir, "updates/release-${release.sha256}.apk")

    private fun signedBy(vararg signers: Signature) = SigningInfo().also {
        shadowOf(it).setSignatures(signers)
    }

    @Before fun setupArchive() {
        apk.parentFile!!.mkdirs()
        apk.writeText("abc")
        installed.longVersionCode = 10L
        installed.signingInfo = signedBy(first)
        archive.packageName = app.packageName
        archive.signingInfo = signedBy(first)
        archive.longVersionCode = 11L
        archive.versionName = release.version
        archive.requestedPermissions = arrayOf(Manifest.permission.INTERNET)
        pm.setPackageArchiveInfo(apk.absolutePath, archive)
    }

    private fun rejected(issue: UpdateIssue = UpdateIssue.INVALID, action: () -> Unit) {
        assertEquals(issue, assertThrows(UpdateError::class.java) { action() }.issue)
    }

    @Test fun checksSizeAndDigestAgainEvenForAnAlreadyValidatedFile() {
        gate.validate(apk, release)
        rejected { gate.validate(apk, release.copy(size = 4)) }
        apk.writeText("abd")
        rejected { gate.validate(apk, release) }
    }

    @Test fun requiresTheExactWeatherReleaseOfThisPackageAndAHigherLongVersionCode() {
        rejected { gate.validate(apk, release.copy(version = "1.2.4")) }
        archive.packageName = "another.package"
        rejected { gate.validate(apk, release) }
        archive.packageName = app.packageName
        archive.requestedPermissions = arrayOf(Manifest.permission.READ_CALENDAR)
        rejected { gate.validate(apk, release) }
        archive.requestedPermissions = arrayOf(Manifest.permission.INTERNET)
        archive.longVersionCode = 9L
        rejected { gate.validate(apk, release) }
        archive.longVersionCode = 10L
        rejected { gate.validate(apk, release) }
        archive.longVersionCode = 1L shl 32
        gate.validate(apk, release)
    }

    @Test fun requiresAllAndOnlyCurrentSignersRegardlessOfOrder() {
        archive.signingInfo = signedBy(second).also {
            shadowOf(it).setPastSigningCertificates(arrayOf(first))
        }
        rejected { gate.validate(apk, release) }
        archive.signingInfo = signedBy(first, second)
        rejected { gate.validate(apk, release) }
        installed.signingInfo = signedBy(second, first)
        gate.validate(apk, release)
        archive.signingInfo = signedBy(first)
        rejected { gate.validate(apk, release) }
        archive.signingInfo = null
        installed.signingInfo = null
        rejected { gate.validate(apk, release) }
    }

    @Test fun validatesOnlyApksInsideTheUpdateCache() {
        val staged = apk.copyTo(File(apk.parentFile, "partial-test.apk"))
        pm.setPackageArchiveInfo(staged.absolutePath, archive)
        gate.validate(staged, release)
        val other = apk.copyTo(File(app.cacheDir, "unrelated.apk"))
        pm.setPackageArchiveInfo(other.absolutePath, archive)
        rejected { gate.validate(other, release) }
    }

    @Test fun permissionSettingsAndReadOnlyInstallerHandoffAreSeparateUserActions() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val screen = shadowOf(activity)
            pm.setCanRequestPackageInstalls(false)
            assertFalse(gate.canInstall())
            rejected(UpdateIssue.INSTALL) { gate.launch(activity, apk) }
            assertNull(screen.nextStartedActivity)
            gate.requestPermission(activity)
            val settings = screen.nextStartedActivity
            assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, settings.action)
            assertEquals("package:${app.packageName}", settings.dataString)

            pm.setCanRequestPackageInstalls(true)
            assertTrue(gate.canInstall())
            assertNull(screen.nextStartedActivity)
            gate.validate(apk, release)
            val expected = FileProvider.getUriForFile(app, "${app.packageName}.updates", apk)
            gate.launch(activity, apk)
            val install = screen.nextStartedActivity
            assertEquals(expected, install.data)
            assertEquals(Intent.ACTION_VIEW, install.action)
            assertEquals("application/vnd.android.package-archive", install.type)
            assertEquals("content://${app.packageName}.updates/updates/${apk.name}", install.dataString)
            assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, install.flags)
            assertNull(screen.nextStartedActivity)
            // Check both URI boundaries against the same root. Robolectric gives every test a
            // new cache directory, while FileProvider caches roots per authority in the process.
            val unrelated = apk.copyTo(File(app.cacheDir, "other.apk"))
            assertThrows(IllegalArgumentException::class.java) {
                FileProvider.getUriForFile(app, "${app.packageName}.updates", unrelated)
            }
        }
    }
}
