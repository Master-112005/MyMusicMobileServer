package com.mymusic.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdaterTest {
    @Test
    fun comparesVersionsNumerically() {
        assertTrue(isNewerVersion("1.4.0", "1.3.0"))
        assertTrue(isNewerVersion("v1.10.0", "1.9.9"))
        assertTrue(isNewerVersion("1.0", "0.9.9"))
        assertFalse(isNewerVersion("1.3.0", "1.3.0"))
        assertFalse(isNewerVersion("1.2.9", "1.3.0"))
        assertFalse(isNewerVersion("not-a-version", "1.3.0"))
    }

    @Test
    fun formatsVersionLabels() {
        assertEquals("v1.4.0", versionLabel("1.4.0"))
        assertEquals("v1.4.0", versionLabel("v1.4.0"))
        assertEquals("", versionLabel("  "))
    }

    @Test
    fun parsesValidUpdateManifest() {
        val manifest = UpdateManifest.parse(
            """
            {
              "version": "v1.4.0",
              "apk": "MyMusicServer-1.4.0.apk",
              "apkUrl": "https://github.com/Master-112005/MyMusicMobileServer/releases/download/v1.4.0/MyMusicServer-1.4.0.apk",
              "sha256": "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
              "notes": "- Update support"
            }
            """.trimIndent(),
        )
        assertNotNull(manifest)
        assertEquals("1.4.0", manifest!!.version)
        assertEquals("MyMusicServer-1.4.0.apk", manifest.apk)
        assertEquals(
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
            manifest.sha256,
        )
        assertEquals("- Update support", manifest.notes)
    }

    @Test
    fun updateManifestRequiresValidVersionAndHttpsUrl() {
        assertNull(UpdateManifest.parse("""{"version":"","apkUrl":"https://example.test/app.apk"}"""))
        assertNull(UpdateManifest.parse("""{"version":"1.4.0","apkUrl":""}"""))
        assertNull(UpdateManifest.parse("""{"version":"1.4.0","apkUrl":"http://example.test/app.apk"}"""))
        assertNull(UpdateManifest.parse("""{"version":"not-a-version","apkUrl":"https://example.test/app.apk"}"""))
    }

    @Test
    fun updateManifestRejectsMissingOrInvalidSha256() {
        assertNull(
            UpdateManifest.parse(
                """{"version":"1.4.0","apkUrl":"https://example.test/app.apk"}""",
            ),
        )
        assertNull(
            UpdateManifest.parse(
                """{"version":"1.4.0","apkUrl":"https://example.test/app.apk","sha256":"bad"}""",
            ),
        )
    }
}
