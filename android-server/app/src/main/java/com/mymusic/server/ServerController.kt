package com.mymusic.server

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Single bridge between the Android UI/service and the Rust `MobileServer`.
 *
 * Polls the native snapshot while the process is alive and supplies Android's
 * discovered LAN / Tailscale addresses whenever the network changes.
 */
object ServerController {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val initLock = Any()
    private val networkLock = Any()

    private val _snapshot = MutableStateFlow(ServerSnapshot())
    val snapshot: StateFlow<ServerSnapshot> = _snapshot.asStateFlow()

    private var appContext: Context? = null
    private var monitor: NetworkMonitor? = null
    private var lastNetwork: DetectedNetwork? = null

    @Volatile
    private var initialized = false

    fun init(context: Context) {
        synchronized(initLock) {
            if (initialized) return
            val app = context.applicationContext
            appContext = app
            NativeBridge.nativeInit(app.filesDir.absolutePath)
            initialized = true

            refreshNetwork(force = true)
            monitor = NetworkMonitor(app) { refreshNetwork(force = false) }.also { it.start() }
            refreshSnapshot()

            scope.launch {
                var ticks = 0
                while (isActive) {
                    val active = _snapshot.value.let { it.running || it.scanning || it.isError }
                    delay(if (active) 500 else 1_500)
                    refreshSnapshot()
                    ticks++
                    if (ticks % 10 == 0) refreshNetwork(force = false)
                }
            }
        }
    }

    fun refreshSnapshot() {
        if (!initialized) return
        val json = runCatching { NativeBridge.nativeSnapshot() }.getOrNull() ?: return
        _snapshot.value = ServerSnapshot.parse(json)
    }

    fun refreshNetworkNow() {
        refreshNetwork(force = true)
    }

    private fun refreshNetwork(force: Boolean) {
        if (!initialized) return
        val context = appContext ?: return
        val detected = monitor?.detect() ?: NetworkAddresses.detectFromContext(context)
        synchronized(networkLock) {
            if (!force && detected == lastNetwork) return
            lastNetwork = detected
            runCatching {
                NativeBridge.nativeSetNetwork(detected.lanIp.orEmpty(), detected.tailscaleIp.orEmpty())
            }
        }
        refreshSnapshot()
    }

    fun setFolder(path: String) {
        val context = appContext ?: return
        NativeBridge.nativeSetFolder(path)
        Prefs.setHasFolder(context, true)
        refreshSnapshot()
    }

    fun setPort(port: Int) {
        NativeBridge.nativeSetPort(port)
        refreshSnapshot()
    }

    fun rescan() {
        NativeBridge.nativeRescan()
        refreshSnapshot()
    }

    fun removePhone() {
        NativeBridge.nativeRemovePhone()
        refreshSnapshot()
    }

    /** Remove one paired phone by snapshot id; other phones stay paired. */
    fun removeDevice(id: Long) {
        if (id > 0L) {
            NativeBridge.nativeRemoveDevice(id)
        } else {
            // Legacy snapshots without device ids only ever had one phone.
            NativeBridge.nativeRemovePhone()
        }
        refreshSnapshot()
    }

    /** Ask the foreground service to start scanning and serving. */
    fun requestStart() {
        val context = appContext ?: return
        refreshNetworkNow()
        val intent = Intent(context, ServerService::class.java)
            .setAction(ServerService.ACTION_START)
        ContextCompat.startForegroundService(context, intent)
        refreshSnapshot()
    }

    /** Called by [ServerService] once it is in the foreground. */
    fun performStart() {
        refreshNetwork(force = true)
        NativeBridge.nativeStart()
        refreshSnapshot()
    }

    /** Stop from the UI: stop the native server and dismiss the service. */
    fun requestStop() {
        val context = appContext ?: return
        NativeBridge.nativeStop()
        context.stopService(Intent(context, ServerService::class.java))
        refreshSnapshot()
    }

    /** Called by [ServerService] when it stops or is destroyed. */
    fun stopFromService() {
        if (!initialized) return
        NativeBridge.nativeStop()
        refreshSnapshot()
    }
}

/** Convenience used before the NetworkMonitor instance exists. */
internal fun NetworkAddresses.detectFromContext(context: Context): DetectedNetwork =
    NetworkMonitor(context) {}.detect()
