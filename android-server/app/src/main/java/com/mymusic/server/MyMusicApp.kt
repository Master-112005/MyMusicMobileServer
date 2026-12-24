package com.mymusic.server

import android.app.Application

class MyMusicApp : Application() {
    override fun onCreate() {
        super.onCreate()
        ServerService.ensureChannel(this)
        ServerController.init(this)
        AppUpdater.init(this)
    }
}
