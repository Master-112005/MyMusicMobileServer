package com.mymusic.server

/** Human readable labels shared by Compose UI and the foreground notification. */
fun ServerSnapshot.statusTitle(): String = when {
    isError -> "Server error"
    status == "scanning" -> "Scanning music…"
    status == "streaming" -> "Streaming to phone"
    status == "paired" -> "Paired with phone"
    status == "waiting_for_phone" -> "Waiting for phone"
    running -> "Starting…"
    else -> "Stopped"
}

fun ServerSnapshot.statusDetail(): String {
    val names = pairedNames
    return when {
        isError -> error ?: "Something went wrong."
        status == "scanning" -> "Reading .mp3 and .m4a files from your music folder."
        status == "streaming" -> if (names.isNotEmpty()) "Streaming to $names." else "Streaming to your phone."
        status == "paired" -> if (names.isNotEmpty()) {
            "Paired with $names. Open MyMusic to start listening."
        } else {
            "A phone is paired. Open MyMusic to start listening."
        }
        status == "waiting_for_phone" -> "Scan the QR code or enter the pairing code in MyMusic."
        running -> "Getting ready."
        else -> "Choose a folder, then start the server to show your address and pairing code."
    }
}

fun ServerSnapshot.notificationTitle(): String = when {
    isError -> "MyMusicServer error"
    status == "scanning" -> "Scanning music…"
    status == "streaming" -> "Streaming to ${pairedNames.ifEmpty { "phone" }}"
    status == "paired" -> "Paired with ${pairedNames.ifEmpty { "phone" }}"
    status == "waiting_for_phone" -> "Waiting for phone"
    running -> "MyMusicServer running"
    else -> "MyMusicServer stopped"
}

fun ServerSnapshot.notificationText(): String {
    if (isError) return error ?: "Server error"
    if (!running) return "Server stopped"
    val parts = mutableListOf<String>()
    if (host != null) parts += "$host:$port"
    if (pairingCode.isNotEmpty()) parts += "Code $pairingCode"
    parts += "$songCount songs"
    return parts.joinToString(" · ")
}
