package com.mymusic.server

import org.json.JSONObject

/** One paired phone from the snapshot; `id` is only used to remove it. */
data class PairedPhone(
    val id: Long,
    val deviceName: String,
)

/** Parsed view of the JSON snapshot returned by the Rust server. */
data class ServerSnapshot(
    val phase: String = "stopped",
    val status: String = "stopped",
    val running: Boolean = false,
    val scanning: Boolean = false,
    val error: String? = null,
    val folder: String? = null,
    val port: Int = 8080,
    val host: String? = null,
    val hostKind: String = "none",
    val url: String? = null,
    val lanIp: String? = null,
    val tailscaleIp: String? = null,
    val pairingCode: String = "",
    val pairingUri: String? = null,
    val qrWidth: Int = 0,
    val qrModules: String = "",
    val paired: Boolean = false,
    val pairedDevice: String? = null,
    val pairedDevices: List<PairedPhone> = emptyList(),
    val songCount: Int = 0,
    val skippedCount: Int = 0,
    val libraryVersion: Long = 0,
    val lockoutSeconds: Long = 0,
    val activeStreams: Int = 0,
    val cpuPercent: Float = 0f,
    val memoryBytes: Long = 0L,
    val memoryTotalBytes: Long = 0L,
    val memoryPercent: Float = 0f,
) {
    val isError: Boolean get() = phase == "error"

    /** Names of all paired phones for cards, details and notifications. */
    val pairedNames: String
        get() = pairedDevices.joinToString(", ") { it.deviceName }.ifEmpty { pairedDevice.orEmpty() }

    companion object {
        /** Parse a snapshot; malformed/empty input yields the stopped defaults. */
        fun parse(json: String): ServerSnapshot {
            return runCatching {
                val root = JSONObject(json)
                val width = root.optInt("qr_width", 0).coerceAtLeast(0)
                val modules = root.optString("qr_modules", "")
                val validQr = width > 0 && modules.length == width * width
                val pairedDevice = root.nullableString("paired_device")
                val parsedDevices = root.optJSONArray("paired_devices")?.let { array ->
                    buildList {
                        for (index in 0 until array.length()) {
                            val item = array.optJSONObject(index) ?: continue
                            val id = item.optLong("id", 0L)
                            val name = item.optString("device_name", "").trim()
                            if (id > 0L && name.isNotEmpty()) add(PairedPhone(id, name))
                        }
                    }
                }.orEmpty()
                // Older native builds only sent `paired_device`.
                val pairedDevices = parsedDevices.ifEmpty {
                    pairedDevice?.let { listOf(PairedPhone(0L, it)) }.orEmpty()
                }
                ServerSnapshot(
                    phase = root.optString("phase", "stopped").ifEmpty { "stopped" },
                    status = root.optString("status", "stopped").ifEmpty { "stopped" },
                    running = root.optBoolean("running", false),
                    scanning = root.optBoolean("scanning", false),
                    error = root.nullableString("error"),
                    folder = root.nullableString("folder"),
                    port = root.optInt("port", 8080).let { if (it in 1..65535) it else 8080 },
                    host = root.nullableString("host"),
                    hostKind = root.optString("host_kind", "none").ifEmpty { "none" },
                    url = root.nullableString("url"),
                    lanIp = root.nullableString("lan_ip"),
                    tailscaleIp = root.nullableString("tailscale_ip"),
                    pairingCode = root.optString("pairing_code", ""),
                    pairingUri = root.nullableString("pairing_uri"),
                    qrWidth = if (validQr) width else 0,
                    qrModules = if (validQr) modules else "",
                    paired = root.optBoolean("paired", false),
                    pairedDevice = pairedDevice ?: pairedDevices.firstOrNull()?.deviceName,
                    pairedDevices = pairedDevices,
                    songCount = root.optInt("song_count", 0).coerceAtLeast(0),
                    skippedCount = root.optInt("skipped_count", 0).coerceAtLeast(0),
                    libraryVersion = root.optLong("library_version", 0),
                    lockoutSeconds = root.optLong("lockout_seconds", 0),
                    activeStreams = root.optInt("active_streams", 0).coerceAtLeast(0),
                    cpuPercent = root.finiteFloat("cpu_percent").coerceIn(0f, 100f),
                    memoryBytes = root.optLong("memory_bytes", 0L).coerceAtLeast(0L),
                    memoryTotalBytes = root.optLong("memory_total_bytes", 0L).coerceAtLeast(0L),
                    memoryPercent = root.finiteFloat("memory_percent").coerceIn(0f, 100f),
                )
            }.getOrElse { ServerSnapshot() }
        }

        private fun JSONObject.finiteFloat(key: String): Float =
            optDouble(key, 0.0).toFloat().takeIf { it.isFinite() } ?: 0f

        private fun JSONObject.nullableString(key: String): String? {
            if (!has(key) || isNull(key)) return null
            return optString(key, "").takeIf { it.isNotEmpty() && it != "null" }
        }
    }
}
