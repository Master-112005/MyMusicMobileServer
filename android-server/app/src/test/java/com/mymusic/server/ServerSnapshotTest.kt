package com.mymusic.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerSnapshotTest {
    @Test
    fun parsesFullSnapshotFromRust() {
        val json = """
            {
              "phase":"running","status":"paired","running":true,"scanning":false,
              "error":null,"folder":"/storage/emulated/0/Music","port":8080,
              "host":"100.64.1.2","host_kind":"tailscale","url":"http://100.64.1.2:8080",
              "lan_ip":"192.168.1.10","tailscale_ip":"100.64.1.2",
              "bound_addrs":["192.168.1.10","100.64.1.2"],
              "pairing_code":"123456",
              "pairing_uri":"hometunes://pair?host=100.64.1.2&port=8080&code=123456",
              "qr_width":2,"qr_modules":"1011",
              "paired":true,"paired_device":"Pixel 9",
              "paired_devices":[{"id":7,"device_name":"Pixel 9"},{"id":8,"device_name":"Tablet"}],
              "song_count":42,"skipped_count":3,
              "library_version":7,"lockout_seconds":0,"active_streams":1,
              "cpu_percent":4.25,"memory_bytes":52428800,
              "memory_total_bytes":8589934592,"memory_percent":0.61
            }
        """.trimIndent()
        val snapshot = ServerSnapshot.parse(json)
        assertEquals("running", snapshot.phase)
        assertEquals("paired", snapshot.status)
        assertTrue(snapshot.running)
        assertFalse(snapshot.scanning)
        assertNull(snapshot.error)
        assertEquals("/storage/emulated/0/Music", snapshot.folder)
        assertEquals(8080, snapshot.port)
        assertEquals("100.64.1.2", snapshot.host)
        assertEquals("tailscale", snapshot.hostKind)
        assertEquals("http://100.64.1.2:8080", snapshot.url)
        assertEquals("192.168.1.10", snapshot.lanIp)
        assertEquals("100.64.1.2", snapshot.tailscaleIp)
        assertEquals("123456", snapshot.pairingCode)
        assertEquals("hometunes://pair?host=100.64.1.2&port=8080&code=123456", snapshot.pairingUri)
        assertEquals(2, snapshot.qrWidth)
        assertEquals("1011", snapshot.qrModules)
        assertTrue(snapshot.paired)
        assertEquals("Pixel 9", snapshot.pairedDevice)
        assertEquals(
            listOf(PairedPhone(7L, "Pixel 9"), PairedPhone(8L, "Tablet")),
            snapshot.pairedDevices,
        )
        assertEquals("Pixel 9, Tablet", snapshot.pairedNames)
        assertEquals(42, snapshot.songCount)
        assertEquals(3, snapshot.skippedCount)
        assertEquals(7L, snapshot.libraryVersion)
        assertEquals(1, snapshot.activeStreams)
        assertEquals(4.25f, snapshot.cpuPercent, 0.0001f)
        assertEquals(52_428_800L, snapshot.memoryBytes)
        assertEquals(8_589_934_592L, snapshot.memoryTotalBytes)
        assertEquals(0.61f, snapshot.memoryPercent, 0.0001f)
    }

    @Test
    fun missingOrInvalidMetricsFallBackToZero() {
        val json = """
            {
              "phase":"running","status":"paired","running":true,
              "cpu_percent":"not-a-number","memory_bytes":-5,
              "memory_total_bytes":-1,"memory_percent":250.0,
              "active_streams":-2
            }
        """.trimIndent()
        val snapshot = ServerSnapshot.parse(json)
        assertEquals(0f, snapshot.cpuPercent, 0f)
        assertEquals(0L, snapshot.memoryBytes)
        assertEquals(0L, snapshot.memoryTotalBytes)
        assertEquals(100f, snapshot.memoryPercent, 0f)
        assertEquals(0, snapshot.activeStreams)

        val legacy = ServerSnapshot.parse("""{"phase":"running","running":true}""")
        assertEquals(0f, legacy.cpuPercent, 0f)
        assertEquals(0L, legacy.memoryBytes)
        assertEquals(0L, legacy.memoryTotalBytes)
        assertEquals(0f, legacy.memoryPercent, 0f)
    }

    @Test
    fun malformedOrEmptyJsonFallsBackToStoppedDefaults() {
        val snapshot = ServerSnapshot.parse("not json")
        assertEquals("stopped", snapshot.phase)
        assertEquals("stopped", snapshot.status)
        assertFalse(snapshot.running)
        assertNull(snapshot.error)
        assertNull(snapshot.folder)
        assertEquals(8080, snapshot.port)
        assertEquals(0, snapshot.qrWidth)
        assertEquals("", snapshot.qrModules)
        assertEquals("Stopped", snapshot.statusTitle())
    }

    @Test
    fun jsonNullFieldsBecomeNullAndBadQrIsRejected() {
        val json = """
            {
              "phase":"running","status":"scanning","running":true,"scanning":true,
              "error":null,"folder":null,"port":0,"host":null,"host_kind":"none",
              "url":null,"lan_ip":null,"tailscale_ip":null,"pairing_code":"654321",
              "pairing_uri":null,"qr_width":3,"qr_modules":"101","paired":false,
              "paired_device":null,"paired_devices":[],"song_count":-4,"skipped_count":0,
              "library_version":1,"lockout_seconds":12,"active_streams":0
            }
        """.trimIndent()
        val snapshot = ServerSnapshot.parse(json)
        assertNull(snapshot.error)
        assertNull(snapshot.folder)
        assertNull(snapshot.host)
        assertNull(snapshot.pairedDevice)
        assertTrue(snapshot.pairedDevices.isEmpty())
        assertEquals(8080, snapshot.port)
        assertEquals(0, snapshot.qrWidth)
        assertEquals("", snapshot.qrModules)
        assertEquals(0, snapshot.songCount)
        assertEquals(12L, snapshot.lockoutSeconds)
        assertTrue(snapshot.scanning)
        assertEquals("Scanning music…", snapshot.statusTitle())
    }

    @Test
    fun notificationTextIncludesAddressCodeAndSongCount() {
        val snapshot = ServerSnapshot(
            phase = "running",
            status = "paired",
            running = true,
            host = "192.168.1.20",
            port = 8080,
            pairingCode = "123456",
            songCount = 7,
            paired = true,
            pairedDevice = "Pixel 9",
        )
        assertEquals("Paired with Pixel 9", snapshot.notificationTitle())
        assertEquals("192.168.1.20:8080 · Code 123456 · 7 songs", snapshot.notificationText())
    }

    @Test
    fun legacySnapshotWithoutDeviceListStillShowsThePairedPhone() {
        val json = """
            {
              "phase":"running","status":"paired","running":true,"scanning":false,
              "paired":true,"paired_device":"Old Phone","song_count":2,
              "library_version":1,"lockout_seconds":0,"active_streams":0
            }
        """.trimIndent()
        val snapshot = ServerSnapshot.parse(json)
        assertEquals("Old Phone", snapshot.pairedDevice)
        assertEquals(listOf(PairedPhone(0L, "Old Phone")), snapshot.pairedDevices)
        assertEquals("Old Phone", snapshot.pairedNames)
    }

    @Test
    fun twoPairedPhonesAreShownTogether() {
        val snapshot = ServerSnapshot(
            status = "paired",
            paired = true,
            pairedDevice = "Pixel 9",
            pairedDevices = listOf(
                PairedPhone(3L, "Pixel 9"),
                PairedPhone(4L, "Tablet"),
            ),
        )
        assertEquals("Pixel 9, Tablet", snapshot.pairedNames)
        assertEquals("Paired with Pixel 9, Tablet", snapshot.notificationTitle())
        assertTrue(snapshot.statusDetail().contains("Pixel 9, Tablet"))
    }
}
