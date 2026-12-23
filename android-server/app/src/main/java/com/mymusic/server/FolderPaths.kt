package com.mymusic.server

import android.content.Context
import android.provider.DocumentsContract

/**
 * Maps a Storage Access Framework tree to a real filesystem path that the Rust
 * scanner (which uses std::fs) can read.
 *
 * Supports internal shared storage (`primary:Music` -> `/storage/emulated/0/Music`),
 * removable SD cards (`1234-ABCD:Music` -> `/storage/1234-ABCD/Music`), and
 * `raw:` document ids. Cloud/document providers have no real path and return null.
 */
object FolderPaths {
    private val volumePattern = Regex("^[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}$")

    fun treeDocumentIdToPath(
        treeDocId: String,
        primaryRoot: String = "/storage/emulated/0",
    ): String? {
        val raw = treeDocId.trim()
        if (raw.isEmpty()) return null
        if (raw.startsWith("raw:")) {
            val path = raw.removePrefix("raw:").trim()
            return path.takeIf { it.startsWith("/") }?.trimEnd('/')?.ifEmpty { "/" }
        }

        val colon = raw.indexOf(':')
        if (colon <= 0) return null
        val volume = raw.substring(0, colon)
        val relative = raw.substring(colon + 1).trim('/')
        val root = when {
            volume.equals("primary", ignoreCase = true) -> primaryRoot
            volumePattern.matches(volume) -> "/storage/$volume"
            volume.equals("home", ignoreCase = true) -> "$primaryRoot/Documents"
            else -> return null
        }.trimEnd('/')
        return if (relative.isEmpty()) root else "$root/$relative"
    }

    fun documentTreeUriToPath(uri: android.net.Uri): String? {
        return try {
            treeDocumentIdToPath(DocumentsContract.getTreeDocumentId(uri))
        } catch (_: Exception) {
            null
        }
    }

    fun appStoragePath(context: Context): String = context.filesDir.absolutePath
}
