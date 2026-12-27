package com.liskovsoft.smartyoutubetv2.common.vox.ota

import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentSender
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.ResolveInfo
import android.os.Build
import android.os.Looper
import android.provider.Settings
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.ArrayDeque
import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
class VoxOtaPermissionAndInstallerTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val app get() = RuntimeEnvironment.getApplication()
    private val apk get() = File(temporaryFolder.root, "update.apk")

    @Test
    @Config(sdk = [21, 22, 23, 24, 25])
    fun legacyApisLaunchWithoutSettings() {
        val context = RecordingContext(app)
        val launched = mutableListOf<File>()
        val result = VoxOtaPermissionPreflight().requestInstall(context, apk) { launched.add(it) }
        assertEquals(VoxOtaPermissionPreflight.Result.LAUNCHED, result)
        assertEquals(listOf(apk), launched)
        assertTrue(context.intents.isEmpty())
    }

    @Test
    @Config(sdk = [26, 31])
    fun deniedPermissionOpensSettingsAndResumeLaunchesOnce() {
        setPermission(false)
        val context = RecordingContext(app)
        val preflight = VoxOtaPermissionPreflight { 100L }
        val launched = mutableListOf<File>()
        val launch: (File) -> Unit = { launched.add(it) }

        assertEquals(VoxOtaPermissionPreflight.Result.WAITING_FOR_PERMISSION,
            preflight.requestInstall(context, apk, launch))
        assertEquals(VoxOtaPermissionPreflight.Result.DUPLICATE,
            preflight.requestInstall(context, apk, launch))
        val intent = context.intents.single()
        assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, intent.action)
        assertEquals("package:" + context.packageName, intent.dataString)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertTrue(launched.isEmpty())

        setPermission(true)
        assertEquals(VoxOtaPermissionPreflight.Result.LAUNCHED, preflight.onResume(context, launch))
        assertEquals(VoxOtaPermissionPreflight.Result.IDLE, preflight.onResume(context, launch))
        assertEquals(VoxOtaPermissionPreflight.Result.DUPLICATE,
            preflight.requestInstall(context, apk, launch))
        assertEquals(listOf(apk), launched)
    }

    @Test
    fun revokedPermissionOnResumeRejectsThePendingRequest() {
        setPermission(false)
        val context = RecordingContext(app)
        val preflight = VoxOtaPermissionPreflight()
        val launch: (File) -> Unit = { fail("Installer must not launch") }
        preflight.requestInstall(context, apk, launch)
        setPermission(true)
        setPermission(false)

        assertEquals(VoxOtaPermissionPreflight.Result.PERMISSION_DENIED, preflight.onResume(context, launch))
        assertEquals(VoxOtaPermissionPreflight.Result.IDLE, preflight.onResume(context, launch))
    }

    @Test
    fun missingSettingsActivityClearsPendingRequest() {
        setPermission(false)
        val context = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) {
                throw ActivityNotFoundException()
            }
        }
        val preflight = VoxOtaPermissionPreflight()
        val launch: (File) -> Unit = { fail("Installer must not launch") }

        assertEquals(VoxOtaPermissionPreflight.Result.SETTINGS_UNAVAILABLE,
            preflight.requestInstall(context, apk, launch))
        assertEquals(VoxOtaPermissionPreflight.Result.IDLE, preflight.onResume(context, launch))
    }

    @Test
    @Config(sdk = [21, 25, 26, 30, 31, 32])
    fun submitCopiesSyncsAndCommitsAcrossApiLevels() {
        if (Build.VERSION.SDK_INT >= 26) setPermission(true)
        val sessions = FakeSessions {}
        assertEquals(42, submit(sessions))
        assertEquals(listOf<Byte>(1, 2, 3), sessions.bytes.toList())
        assertTrue(sessions.synced)
        assertTrue(sessions.committed)
        assertTrue(sessions.streamClosed)
        assertTrue(sessions.sessionClosed)
        assertTrue(sessions.abandoned.isEmpty())
    }

    @Test
    fun sameLengthWrongDigestAbandonsBeforeFsyncAndCommit() {
        setPermission(true)
        val sessions = FakeSessions { fail("Digest mismatch must be detected before fsync") }
        // The expected digest is a valid 32-byte SHA-256 for different bytes of the same length.
        val wrongDigest = MessageDigest.getInstance("SHA-256").digest(byteArrayOf(1, 2, 4))
        try {
            submit(sessions, wrongDigest)
            fail("Expected an IOException")
        } catch (e: IOException) {
            assertEquals("APK bytes differ from the validated file", e.message)
        }
        assertEquals(listOf<Byte>(1, 2, 3), sessions.bytes.toList())
        assertFalse(sessions.synced)
        assertAbandoned(sessions)
    }

    @Test
    @Config(sdk = [26, 31, 32])
    fun sameCallbackDeliversPendingThenSuccessAndRejectsReplay() {
        setPermission(true)
        val context = RecordingContext(app)
        val state = VoxOtaInstallState(context)
        val record = active(createSession(app.packageName))
        val sessions = FakeSessions(record.id) {}
        val receiver = ComponentName(app, VoxOtaInstallStatusReceiver::class.java)
        val bytes = byteArrayOf(1, 2, 3)
        apk.writeBytes(bytes)
        VoxOtaSessionInstaller(sessions).submit(
            app, apk, MessageDigest.getInstance("SHA-256").digest(bytes), receiver, record.attempt,
            { state.save(record.copy(phase = VoxOtaInstallState.Phase.WRITING)) },
            { state.save(record) }
        )
        val action = VoxOtaSessionInstaller.statusAction(app)
        val base = Intent(action).setComponent(receiver).setData(VoxOtaSessionInstaller.attemptUri(record.attempt))
        val mutable = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        val callback = checkNotNull(PendingIntent.getBroadcast(app, record.id, base, PendingIntent.FLAG_NO_CREATE or mutable))
        val callbackFlags = shadowOf(callback).flags
        assertEquals(0, callbackFlags and PendingIntent.FLAG_ONE_SHOT)
        assertEquals(mutable, callbackFlags and PendingIntent.FLAG_MUTABLE)

        val confirmation = Intent("test.confirm")
        val systemActivity = ActivityInfo().apply {
            name = "SystemConfirmation"
            packageName = "test.system.installer"
            applicationInfo = ApplicationInfo().apply { flags = ApplicationInfo.FLAG_SYSTEM }
        }
        shadowOf(app.packageManager).setResolveInfosForIntent(confirmation, listOf(ResolveInfo().apply {
            activityInfo = systemActivity
            isDefault = true
        }))
        val pending = statusExtras(record.id, PackageInstaller.STATUS_PENDING_USER_ACTION)
            .putExtra(Intent.EXTRA_INTENT, confirmation)
        sessions.sendStatus(pending)
        shadowOf(Looper.getMainLooper()).idle()
        val pendingBroadcast = shadowOf(app).broadcastIntents.lastOrNull { it.action == action }
            ?: Intent(shadowOf(callback).savedIntent).apply { fillIn(pending, 0) }
        state.handle(pendingBroadcast)
        state.handle(pendingBroadcast)
        assertEquals(ComponentName(systemActivity.packageName, systemActivity.name), context.intents.single().component)
        assertEquals(VoxOtaInstallState.Phase.CONFIRMATION_REQUESTED, state.active()?.phase)

        setInstalledVersion(record.version.toInt())
        val successExtras = statusExtras(record.id, PackageInstaller.STATUS_SUCCESS)
        sessions.sendStatus(successExtras)
        shadowOf(Looper.getMainLooper()).idle()
        val successBroadcast = shadowOf(app).broadcastIntents.lastOrNull { it.action == action }
            ?: Intent(shadowOf(callback).savedIntent).apply { fillIn(successExtras, 0) }
        assertEquals(PackageInstaller.STATUS_SUCCESS, successBroadcast.getIntExtra(PackageInstaller.EXTRA_STATUS, -1))
        state.handle(successBroadcast)
        assertNull(state.active())
        state.handle(pendingBroadcast)
        assertEquals(1, context.intents.size)
    }

    @Test
    fun abortedCallbackOnlyAbandonsMatchingOwnedSession() {
        val state = VoxOtaInstallState(app)
        val owned = active(createSession(app.packageName))
        val unrelatedId = createSession("test.other.package")
        state.save(owned)
        val savedOwned = checkNotNull(state.active())
        assertEquals(owned.copy(updatedAtMs = savedOwned.updatedAtMs), savedOwned)
        val rawBefore = app.getSharedPreferences("vox_ota_active_install", Context.MODE_PRIVATE).all.toMap()
        val aborted = statusIntent(owned, PackageInstaller.STATUS_FAILURE_ABORTED)
        state.handle(Intent(aborted).putExtra(PackageInstaller.EXTRA_SESSION_ID, unrelatedId))
        state.handle(Intent(aborted).putExtra(PackageInstaller.EXTRA_PACKAGE_NAME, "test.other.package"))
        state.handle(Intent(aborted).setData(VoxOtaSessionInstaller.attemptUri("previous-attempt")))
        assertEquals(savedOwned, state.active())
        assertEquals(rawBefore, app.getSharedPreferences("vox_ota_active_install", Context.MODE_PRIVATE).all)
        assertTrue(app.packageManager.packageInstaller.getSessionInfo(owned.id) != null)

        state.handle(aborted)
        assertNull(app.packageManager.packageInstaller.getSessionInfo(owned.id))
        assertNull(state.active())
        assertTrue(app.packageManager.packageInstaller.getSessionInfo(unrelatedId) != null)
    }

    @Test
    fun startupReconcilesInstalledAndMissingSessionsAndAbandonsUncommittedSession() {
        setInstalledVersion(10)
        val state = VoxOtaInstallState(app)
        state.save(active(createSession(app.packageName)).copy(version = 10))
        VoxOtaInstallState(app).reconcile()
        assertNull(state.active())

        state.save(active(999))
        VoxOtaInstallState(app).reconcile()
        assertNull(state.active())

        val uncommitted = active(createSession(app.packageName)).copy(phase = VoxOtaInstallState.Phase.WRITING)
        state.save(uncommitted)
        VoxOtaInstallState(app).reconcile()
        assertNull(state.active())
        assertNull(app.packageManager.packageInstaller.getSessionInfo(uncommitted.id))
    }

    @Test
    fun managerQueuesValidationAndResumesThroughTheSessionInstallerOnce() {
        setInstalledVersion(10)
        setPermission(false)
        val context = RecordingContext(app)
        val tasks = ArrayDeque<Runnable>()
        val sessions = FakeSessions {}
        val state = VoxOtaInstallState(app)
        val manager = VoxOtaUpdateManager(context, Executor { tasks.addLast(it) }, { VoxOtaSessionInstaller(sessions) }) {
            _, file, _, _, _, _ -> assertEquals(apk, file)
        }
        RandomAccessFile(apk, "rw").use { it.setLength(VoxOtaPreInstallValidator.MIN_SANE_APK_SIZE) }
        shadowOf(app.packageManager).setPackageArchiveInfo(apk.absolutePath, PackageInfo().apply {
            packageName = app.packageName
            versionCode = 11
            applicationInfo = ApplicationInfo()
        })
        assertTrue(manager.installUpdate(apk))
        assertTrue(context.intents.isEmpty())
        assertFalse(sessions.committed)
        tasks.removeFirst().run()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, context.intents.single().action)
        assertFalse(sessions.committed)

        setPermission(true)
        assertTrue(manager.resumePendingInstallIfPermitted())
        assertFalse(manager.resumePendingInstallIfPermitted())
        assertFalse(sessions.committed)
        tasks.removeFirst().run()
        assertTrue(sessions.committed)
        val record = checkNotNull(state.active())
        assertEquals(11L, record.version)
        assertEquals(app.packageName, record.packageName)
        assertEquals(VoxOtaInstallState.Phase.COMMITTED, record.phase)
        assertTrue(record.attempt.isNotBlank())

        var finished = false
        manager.handleInstallStatus(statusIntent(record, PackageInstaller.STATUS_FAILURE)) { finished = true }
        assertFalse(finished)
        tasks.removeFirst().run()
        assertTrue(finished)
        assertNull(state.active())
    }

    @Test
    fun managerRejectsApkWhoseVersionDiffersFromSelectedRelease() {
        setInstalledVersion(10)
        setPermission(true)
        val context = RecordingContext(app)
        val tasks = ArrayDeque<Runnable>()
        val sessions = FakeSessions {}
        val manager = VoxOtaUpdateManager(context, Executor { tasks.addLast(it) }, { VoxOtaSessionInstaller(sessions) }) {
            _, _, _, _, _, _ ->
        }
        val rel = VoxReleaseInfo("v32.83-vox.12.1", "32.83-vox.12.1", emptyList(), emptyList(), null, false, 12L)
        val asset = VoxReleaseAsset("test.apk", "https://example.com/test.apk", 1024L, null, null, "universal")
        manager.setFrozenTargetForTesting(rel, asset)
        RandomAccessFile(apk, "rw").use { it.setLength(VoxOtaPreInstallValidator.MIN_SANE_APK_SIZE) }
        shadowOf(app.packageManager).setPackageArchiveInfo(apk.absolutePath, PackageInfo().apply {
            packageName = app.packageName
            versionCode = 11
            applicationInfo = ApplicationInfo()
        })
        val errors = mutableListOf<VoxOtaErrorCode>()
        assertTrue(manager.installUpdate(apk) { errors.add(it) })
        tasks.removeFirst().run()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(sessions.committed)
        assertEquals(listOf(VoxOtaErrorCode.APK_INVALID), errors)
    }

    @Test
    fun fsyncFailureClosesAndAbandonsWithoutCommit() {
        setPermission(true)
        val failure = IOException("fsync failed")
        val sessions = FakeSessions { throw failure }

        try {
            submit(sessions)
            fail("Expected an IOException")
        } catch (actual: IOException) {
            assertSame(failure, actual)
        }
        assertAbandoned(sessions)
    }

    @Test
    fun permissionRevokedWhileWritingAbandonsWithoutCommit() {
        setPermission(true)
        val sessions = FakeSessions { setPermission(false) }

        try {
            submit(sessions)
            fail("Expected a SecurityException")
        } catch (expected: SecurityException) {
            assertAbandoned(sessions)
        }
    }

    @Test
    fun onlyExplicitSuccessIsSuccessful() {
        val result = Intent()
        assertTrue(VoxOtaSessionInstaller.readStatus(result) is VoxOtaSessionInstaller.Status.Failure)

        result.putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_PENDING_USER_ACTION)
        result.putExtra(Intent.EXTRA_INTENT, Intent("confirm"))
        val pending = VoxOtaSessionInstaller.readStatus(result) as VoxOtaSessionInstaller.Status.PendingUserAction
        assertEquals("confirm", pending.confirmation.action)

        result.putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE_ABORTED)
        assertSame(VoxOtaSessionInstaller.Status.Aborted, VoxOtaSessionInstaller.readStatus(result))
        result.putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_SUCCESS)
        assertSame(VoxOtaSessionInstaller.Status.Success, VoxOtaSessionInstaller.readStatus(result))
    }

    private fun setPermission(allowed: Boolean) {
        shadowOf(app.packageManager).setCanRequestPackageInstalls(allowed)
    }

    private fun submit(sessions: FakeSessions, expectedDigest: ByteArray? = null): Int {
        val bytes = byteArrayOf(1, 2, 3)
        apk.writeBytes(bytes)
        val digest = expectedDigest ?: MessageDigest.getInstance("SHA-256").digest(bytes)
        return VoxOtaSessionInstaller(sessions).submit(app, apk, digest, ComponentName(app.packageName, "Receiver"))
    }

    private fun createSession(packageName: String): Int =
        app.packageManager.packageInstaller.createSession(
            PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(packageName)
            }
        )

    private fun active(id: Int) = VoxOtaInstallState.Active(
        id, 100, app.packageName, "current-attempt", VoxOtaInstallState.Phase.COMMITTED
    )

    private fun statusExtras(id: Int, status: Int) = Intent()
        .putExtra(PackageInstaller.EXTRA_SESSION_ID, id)
        .putExtra(PackageInstaller.EXTRA_STATUS, status)

    private fun statusIntent(active: VoxOtaInstallState.Active, status: Int) = statusExtras(active.id, status)
        .setAction(VoxOtaSessionInstaller.statusAction(app))
        .setData(VoxOtaSessionInstaller.attemptUri(active.attempt))

    private fun setInstalledVersion(version: Int) {
        shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName).versionCode = version
    }

    private fun assertAbandoned(sessions: FakeSessions) {
        assertTrue(sessions.streamClosed)
        assertTrue(sessions.sessionClosed)
        assertFalse(sessions.committed)
        assertEquals(listOf(42), sessions.abandoned)
    }

    private class RecordingContext(base: Context) : ContextWrapper(base) {
        val intents = mutableListOf<Intent>()

        override fun startActivity(intent: Intent) {
            intents.add(intent)
        }
    }

    private class FakeSessions(private val id: Int = 42, private val onFsync: () -> Unit) : VoxOtaSessionInstaller.Sessions {
        var streamClosed = false
        var sessionClosed = false
        var committed = false
        var synced = false
        var bytes = byteArrayOf()
        private var statusSender: IntentSender? = null
        val abandoned = mutableListOf<Int>()

        fun sendStatus(intent: Intent) {
            checkNotNull(statusSender).sendIntent(RuntimeEnvironment.getApplication(), 0, intent, null, null)
        }

        override fun create() = id

        override fun open(id: Int): VoxOtaSessionInstaller.Session = object : VoxOtaSessionInstaller.Session {
            override fun openWrite(length: Long): OutputStream = object : ByteArrayOutputStream() {
                override fun close() {
                    streamClosed = true
                    bytes = toByteArray()
                    super.close()
                }
            }

            override fun fsync(output: OutputStream) {
                synced = true
                onFsync()
            }

            override fun commit(sender: IntentSender) {
                statusSender = sender
                committed = true
            }

            override fun close() {
                sessionClosed = true
            }
        }

        override fun abandon(id: Int) {
            abandoned.add(id)
        }
    }
}
