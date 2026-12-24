package com.mymusic.server

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject

internal enum class AppUpdateState {
    Idle,
    Checking,
    Available,
    Downloading,
    Ready,
    Error,
    Current,
}

internal data class AppUpdateStatus(
    val state: AppUpdateState = AppUpdateState.Idle,
    val currentVersion: String = "",
    val version: String? = null,
    val percent: Int = 0,
    val message: String? = null,
    val notes: String? = null,
)

internal enum class InstallResult {
    Started,
    NeedsPermission,
    Failed,
}

internal data class UpdateManifest(
    val version: String,
    val apkUrl: String,
    val apk: String? = null,
    val sha256: String? = null,
    val notes: String? = null,
) {
    companion object {
        /** Parse and validate the `update.json` published with each release. */
        fun parse(json: String): UpdateManifest? {
            return runCatching {
                val root = JSONObject(json)
                val version = normalizeVersion(root.optString("version", ""))
                if (version.isEmpty() || parseVersion(version) == null) return null
                val apkUrl = root.optString("apkUrl", "").trim()
                if (!apkUrl.startsWith("https://")) return null
                val apk = root.optString("apk", "").trim().ifEmpty { null }
                val digest = root.optString("sha256", "").trim().lowercase(Locale.US)
                val sha256 = digest.takeIf { it.matches(Regex("^[0-9a-f]{64}$")) } ?: return null
                val notes = root.optString("notes", "").trim().ifEmpty { null }
                UpdateManifest(
                    version = version,
                    apkUrl = apkUrl,
                    apk = apk,
                    sha256 = sha256,
                    notes = notes,
                )
            }.getOrNull()
        }
    }
}

internal fun normalizeVersion(raw: String): String = raw.trim().trimStart('v', 'V')

internal fun versionLabel(value: String): String {
    val text = value.trim()
    if (text.isEmpty()) return ""
    return if (text.startsWith('v') || text.startsWith('V')) "v${text.drop(1)}" else "v$text"
}

internal fun parseVersion(raw: String): List<Long>? {
    val trimmed = normalizeVersion(raw)
    if (trimmed.isEmpty()) return null
    val core = trimmed.split('-', '+').firstOrNull().orEmpty()
    if (core.isEmpty()) return null
    val parts = core.split('.').map { it.toLongOrNull() ?: return null }
    return parts.takeIf { it.isNotEmpty() }
}

internal fun isNewerVersion(remote: String, current: String): Boolean {
    val remoteParts = parseVersion(remote) ?: return false
    val currentParts = parseVersion(current) ?: return false
    val length = maxOf(remoteParts.size, currentParts.size)
    for (index in 0 until length) {
        val remotePart = remoteParts.getOrElse(index) { 0L }
        val currentPart = currentParts.getOrElse(index) { 0L }
        if (remotePart != currentPart) return remotePart > currentPart
    }
    return false
}

/**
 * Checks GitHub Releases for a newer signed APK, downloads it into the app's
 * cache and hands it to Android's package installer. Mirrors MyPlayer's
 * automatic update check, progress UI, and restart/install prompts.
 */
internal object AppUpdater {
    private const val UPDATE_URL =
        "https://github.com/Master-112005/MyMusicMobileServer/releases/latest/download/update.json"
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 60_000

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val _status = MutableStateFlow(AppUpdateStatus())
    val status: StateFlow<AppUpdateStatus> = _status.asStateFlow()

    private var appContext: Context? = null
    private var manifest: UpdateManifest? = null
    private var downloadedFile: File? = null
    private var pendingInstall = false

    fun init(context: Context) {
        val application = context.applicationContext
        appContext = application
        val version = runCatching {
            application.packageManager.getPackageInfo(application.packageName, 0).versionName
        }.getOrNull().orEmpty()
        _status.update { it.copy(currentVersion = version) }
    }

    fun canRequestPackageInstalls(context: Context): Boolean =
        context.packageManager.canRequestPackageInstalls()

    /** Check the latest release. Automatic checks stay quiet when offline. */
    fun check(manual: Boolean) {
        val context = appContext ?: return
        scope.launch {
            val current = synchronized(lock) {
                val state = _status.value.state
                if (state == AppUpdateState.Checking || state == AppUpdateState.Downloading) {
                    return@launch
                }
                if (manual && state == AppUpdateState.Ready) return@launch
                _status.update {
                    it.copy(state = AppUpdateState.Checking, percent = 0, message = null)
                }
                if (_status.value.currentVersion.isEmpty()) {
                    val installedVersion = runCatching {
                        context.packageManager
                            .getPackageInfo(context.packageName, 0)
                            .versionName
                    }.getOrNull().orEmpty()
                    if (installedVersion.isNotEmpty()) {
                        _status.update { it.copy(currentVersion = installedVersion) }
                    }
                }
                _status.value.currentVersion.ifEmpty {
                    runCatching {
                        context.packageManager
                            .getPackageInfo(context.packageName, 0)
                            .versionName
                    }.getOrNull().orEmpty()
                }
            }

            try {
                val body = fetchText(UPDATE_URL)
                val parsed = UpdateManifest.parse(body)
                    ?: error("The update manifest has no valid release information.")
                synchronized(lock) {
                    if (isNewerVersion(parsed.version, current)) {
                        manifest = parsed
                        downloadedFile = null
                        _status.update {
                            it.copy(
                                state = AppUpdateState.Available,
                                version = parsed.version,
                                percent = 0,
                                message = null,
                                notes = parsed.notes,
                            )
                        }
                    } else {
                        manifest = null
                        downloadedFile = null
                        _status.update {
                            it.copy(
                                state = AppUpdateState.Current,
                                version = current,
                                percent = 0,
                                message = null,
                                notes = null,
                            )
                        }
                    }
                }
            } catch (_: Exception) {
                synchronized(lock) {
                    runCatching {
                        context.packageManager
                            .getPackageInfo(context.packageName, 0)
                            .versionName
                    }.getOrNull()?.let { version ->
                        if (_status.value.currentVersion.isEmpty()) {
                            _status.update { it.copy(currentVersion = version) }
                        }
                    }
                    if (manual) {
                        _status.update {
                            it.copy(
                                state = AppUpdateState.Error,
                                percent = 0,
                                message = "Couldn't check for updates. Check your connection and try again.",
                            )
                        }
                    } else {
                        _status.update {
                            it.copy(state = AppUpdateState.Idle, percent = 0, message = null)
                        }
                    }
                }
            }
        }
    }

    /** Download the available update in the background, publishing progress. */
    fun download() {
        val context = appContext ?: return
        scope.launch {
            val update = synchronized(lock) {
                if (_status.value.state == AppUpdateState.Downloading) return@launch
                val pending = manifest ?: return@launch
                val state = _status.value.state
                if (state != AppUpdateState.Available && state != AppUpdateState.Error) {
                    return@launch
                }
                _status.update {
                    it.copy(
                        state = AppUpdateState.Downloading,
                        version = pending.version,
                        percent = 0,
                        message = null,
                    )
                }
                pending
            }

            try {
                val file = downloadToCache(context, update)
                synchronized(lock) {
                    downloadedFile = file
                    _status.update {
                        it.copy(
                            state = AppUpdateState.Ready,
                            version = update.version,
                            percent = 100,
                            message = null,
                        )
                    }
                }
            } catch (_: Exception) {
                synchronized(lock) {
                    if (manifest != null) {
                        _status.update {
                            it.copy(
                                state = AppUpdateState.Available,
                                percent = 0,
                                message = "Could not download the update. Check your connection and try again.",
                            )
                        }
                    } else {
                        _status.update {
                            it.copy(
                                state = AppUpdateState.Error,
                                percent = 0,
                                message = "Could not download the update. Try again.",
                            )
                        }
                    }
                }
            }
        }
    }

    /**
     * Open Android's package installer for the downloaded APK. If the user has
     * not granted install permission yet, open the system setting and finish
     * the install automatically when they return.
     */
    fun install(context: Context): InstallResult {
        val application = context.applicationContext
        val file = synchronized(lock) {
            if (_status.value.state != AppUpdateState.Ready) return InstallResult.Failed
            val existing = downloadedFile?.takeIf { it.isFile }
            if (existing == null) {
                downloadedFile = null
                _status.update {
                    it.copy(
                        state = AppUpdateState.Available,
                        percent = 0,
                        message = "The downloaded update is missing. Download it again.",
                    )
                }
                return InstallResult.Failed
            }
            existing
        }
        if (!application.packageManager.canRequestPackageInstalls()) {
            pendingInstall = true
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${application.packageName}"),
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            return try {
                application.startActivity(intent)
                InstallResult.NeedsPermission
            } catch (_: Exception) {
                pendingInstall = false
                InstallResult.Failed
            }
        }
        return launchInstaller(application, file)
    }

    /** Called when the app resumes so a pending install continues after permission is granted. */
    fun continuePendingInstall(context: Context) {
        if (!pendingInstall) return
        val application = context.applicationContext
        if (!application.packageManager.canRequestPackageInstalls()) return
        val file = synchronized(lock) { downloadedFile?.takeIf { it.isFile } } ?: return
        pendingInstall = false
        launchInstaller(application, file)
    }

    private fun launchInstaller(context: Context, file: File): InstallResult {
        val uri = runCatching {
            FileProvider.getUriForFile(context, "${context.packageName}.updates", file)
        }.getOrNull() ?: return InstallResult.Failed
        val viewIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(viewIntent)
            pendingInstall = false
            InstallResult.Started
        } catch (_: Exception) {
            try {
                val fallback = Intent(Intent.ACTION_INSTALL_PACKAGE, uri).apply {
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                    putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true)
                }
                context.startActivity(fallback)
                pendingInstall = false
                InstallResult.Started
            } catch (_: Exception) {
                InstallResult.Failed
            }
        }
    }

    private fun fetchText(url: String): String {
        val connection = openConnection(url, "application/json")
        return try {
            val code = connection.responseCode
            if (code !in 200..299) error("Update server returned HTTP $code.")
            connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    private fun downloadToCache(context: Context, update: UpdateManifest): File {
        val updates = File(context.cacheDir, "updates").apply { mkdirs() }
        val part = File(updates, "MyMusicServer-${update.version}.apk.part")
        val destination = File(updates, "MyMusicServer-${update.version}.apk")
        if (part.exists()) part.delete()
        if (destination.exists()) destination.delete()

        val connection = openConnection(update.apkUrl, "application/vnd.android.package-archive, */*")
        try {
            val code = connection.responseCode
            if (code !in 200..299) error("Update download returned HTTP $code.")
            val total = connection.contentLengthLong
            val digest = MessageDigest.getInstance("SHA-256")
            var downloaded = 0L
            var lastPercent = -1
            connection.inputStream.use { input ->
                part.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        downloaded += read
                        if (total > 0) {
                            val percent = ((downloaded * 100) / total).toInt().coerceIn(0, 100)
                            if (percent != lastPercent) {
                                lastPercent = percent
                                _status.update {
                                    if (it.state == AppUpdateState.Downloading) {
                                        it.copy(percent = percent)
                                    } else {
                                        it
                                    }
                                }
                            }
                        }
                    }
                    output.flush()
                }
            }
            if (total > 0 && downloaded != total) {
                part.delete()
                error("The update download was incomplete.")
            }
            val digestHex = digest.digest().joinToString("") { byte ->
                (byte.toInt() and 0xff).toString(16).padStart(2, '0')
            }
            if (!digestHex.equals(update.sha256, ignoreCase = true)) {
                part.delete()
                error("Downloaded update failed SHA-256 verification.")
            }
            if (!part.renameTo(destination)) {
                part.copyTo(destination, overwrite = true)
                part.delete()
            }
            return destination
        } finally {
            connection.disconnect()
        }
    }

    private fun openConnection(url: String, accept: String): HttpURLConnection {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = CONNECT_TIMEOUT_MS
        connection.readTimeout = READ_TIMEOUT_MS
        connection.instanceFollowRedirects = true
        connection.setRequestProperty("User-Agent", "MyMusicServer-Android/${_status.value.currentVersion}")
        connection.setRequestProperty("Cache-Control", "no-cache")
        connection.setRequestProperty("Accept", accept)
        return connection
    }
}
