package com.mymusic.server

/**
 * JNI surface of the shared Rust server library (`libmymusic_server.so`).
 *
 * The heavy lifting lives in the Rust `mobile` module and the existing
 * `core` / `api` / `pairing` / `library` modules, so Android and Windows share
 * the exact same HTTP API, pairing rules and scanner.
 */
object NativeBridge {
    init {
        System.loadLibrary("mymusic_server")
    }

    @JvmStatic
    external fun nativeInit(settingsDir: String)

    @JvmStatic
    external fun nativeSnapshot(): String

    @JvmStatic
    external fun nativeSetFolder(path: String)

    @JvmStatic
    external fun nativeSetPort(port: Int)

    @JvmStatic
    external fun nativeSetNetwork(lanIp: String, tailscaleIp: String)

    @JvmStatic
    external fun nativeStart()

    @JvmStatic
    external fun nativeStop()

    @JvmStatic
    external fun nativeRescan()

    @JvmStatic
    external fun nativeRemovePhone()

    @JvmStatic
    external fun nativeRemoveDevice(id: Long)
}
