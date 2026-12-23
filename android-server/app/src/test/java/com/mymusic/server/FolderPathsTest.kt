package com.mymusic.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FolderPathsTest {
    @Test
    fun mapsInternalSharedStorageTreeToRealPath() {
        assertEquals(
            "/storage/emulated/0/Music",
            FolderPaths.treeDocumentIdToPath("primary:Music"),
        )
        assertEquals(
            "/storage/emulated/0/Music/Albums/Rock",
            FolderPaths.treeDocumentIdToPath("primary:Music/Albums/Rock/"),
        )
        assertEquals(
            "/storage/emulated/0",
            FolderPaths.treeDocumentIdToPath("primary:"),
        )
    }

    @Test
    fun mapsSdCardAndRawDocumentIds() {
        assertEquals(
            "/storage/1234-ABCD/Music",
            FolderPaths.treeDocumentIdToPath("1234-ABCD:Music"),
        )
        assertEquals(
            "/storage/emulated/0/Music",
            FolderPaths.treeDocumentIdToPath("raw:/storage/emulated/0/Music"),
        )
    }

    @Test
    fun mapsHomeDocumentsAndHonoursCustomPrimaryRoot() {
        assertEquals(
            "/storage/emulated/0/Documents/Music",
            FolderPaths.treeDocumentIdToPath("home:Music"),
        )
        assertEquals(
            "/data/media/0/Music",
            FolderPaths.treeDocumentIdToPath("primary:Music", primaryRoot = "/data/media/0"),
        )
    }

    @Test
    fun unsupportedProvidersAndMalformedIdsReturnNull() {
        assertNull(FolderPaths.treeDocumentIdToPath(""))
        assertNull(FolderPaths.treeDocumentIdToPath("no-colon"))
        assertNull(FolderPaths.treeDocumentIdToPath("downloads:Music"))
        assertNull(FolderPaths.treeDocumentIdToPath("provider:folder"))
        assertNull(FolderPaths.treeDocumentIdToPath("raw:relative/path"))
    }
}
