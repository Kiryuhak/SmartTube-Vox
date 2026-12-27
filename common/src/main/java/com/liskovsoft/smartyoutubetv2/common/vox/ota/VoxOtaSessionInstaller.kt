package com.liskovsoft.smartyoutubetv2.common.vox.ota

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageInstaller
import android.os.Build
import android.net.Uri
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest

/** Submits OTA APKs. The app's private broadcast receiver handles the asynchronous result. */
class VoxOtaSessionInstaller internal constructor(private val sessions: Sessions) {
    constructor(context: Context) : this(AndroidSessions(context.packageManager.packageInstaller, context.packageName))

    sealed class Status {
        object Success : Status()
        object Aborted : Status()
        data class PendingUserAction(val confirmation: Intent) : Status()
        data class Failure(val code: Int, val message: String?) : Status()
    }

    /**
     * Call on an I/O thread. Supply the SHA-256 of the validated APK (32 raw bytes)
     * and an app-owned, non-exported receiver. The returned ID identifies the submission.
     */
    fun submit(
        context: Context,
        validatedApk: File,
        validatedSha256: ByteArray,
        statusReceiver: ComponentName
    ): Int = submit(context, validatedApk, validatedSha256, statusReceiver, null, {}, {})

    internal fun submit(
        context: Context,
        validatedApk: File,
        validatedSha256: ByteArray,
        statusReceiver: ComponentName,
        attempt: String?,
        onCreated: (Int) -> Unit,
        beforeCommit: () -> Unit
    ): Int {
        require(validatedSha256.size == 32)
        require(statusReceiver.packageName == context.packageName)
        val expectedDigest = validatedSha256.copyOf()
        checkPermission(context)

        val sessionId = sessions.create()
        var callback: PendingIntent? = null
        var committed = false
        try {
            onCreated(sessionId)
            sessions.open(sessionId).use { session ->
                validatedApk.inputStream().use { input ->
                    val length = input.channel.size()
                    val digest = MessageDigest.getInstance("SHA-256")
                    session.openWrite(length).use { output ->
                        val copied = java.security.DigestInputStream(input, digest).copyTo(output)
                        if (copied != length || !MessageDigest.isEqual(expectedDigest, digest.digest())) {
                            throw IOException("APK bytes differ from the validated file")
                        }
                        session.fsync(output)
                    }
                }
                callback = statusCallback(context, statusReceiver, sessionId, attempt)
                checkPermission(context)
                beforeCommit()
                session.commit(checkNotNull(callback).intentSender)
                committed = true
            }
        } catch (failure: Exception) {
            if (committed) return sessionId
            callback?.cancel()
            try {
                sessions.abandon(sessionId)
            } catch (cleanupFailure: Exception) {
                failure.addSuppressed(cleanupFailure)
            }
            throw failure
        }
        return sessionId
    }

    internal interface Sessions {
        fun create(): Int
        fun open(id: Int): Session
        fun abandon(id: Int)
    }

    internal interface Session : Closeable {
        fun openWrite(length: Long): OutputStream
        fun fsync(output: OutputStream)
        fun commit(sender: IntentSender)
    }

    private class AndroidSessions(
        private val installer: PackageInstaller,
        private val packageName: String
    ) : Sessions {
        override fun create(): Int =
            installer.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(packageName)
            })

        override fun open(id: Int): Session {
            val session = installer.openSession(id)
            return object : Session {
                override fun openWrite(length: Long) = session.openWrite("base.apk", 0, length)
                override fun fsync(output: OutputStream) = session.fsync(output)
                override fun commit(sender: IntentSender) = session.commit(sender)
                override fun close() = session.close()
            }
        }

        override fun abandon(id: Int) = installer.abandonSession(id)
    }

    companion object {
        /** Decode a callback delivered to the private receiver. Launch confirmation from the host UI. */
        @Suppress("DEPRECATION")
        fun readStatus(intent: Intent): Status {
            val code = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
            val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
            return when (code) {
                PackageInstaller.STATUS_SUCCESS -> Status.Success
                PackageInstaller.STATUS_FAILURE_ABORTED -> Status.Aborted
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    val confirmation = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                    if (confirmation != null) Status.PendingUserAction(confirmation)
                    else Status.Failure(code, "Missing installer confirmation intent")
                }
                else -> Status.Failure(code, message)
            }
        }

        private fun checkPermission(context: Context) {
            if (!VoxOtaPermissionPreflight.canInstall(context)) {
                throw SecurityException("Permission to request package installs is denied")
            }
        }

        internal fun statusAction(context: Context) = "${context.packageName}.vox.ota.INSTALL_STATUS"

        internal fun attemptUri(attempt: String): Uri = Uri.fromParts("vox-ota", attempt, null)

        private fun statusCallback(context: Context, receiver: ComponentName, id: Int, attempt: String?): PendingIntent {
            val intent = Intent(statusAction(context)).setComponent(receiver)
            if (attempt != null) intent.data = attemptUri(attempt)
            var flags = PendingIntent.FLAG_UPDATE_CURRENT
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) flags = flags or PendingIntent.FLAG_MUTABLE
            return PendingIntent.getBroadcast(context, id, intent, flags)
        }
    }
}
