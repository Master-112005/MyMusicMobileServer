package com.mymusic.server

import android.app.Application

class HomeTunesApp : Application() {
    override fun onCreate() {
        super.onCreate()
        ServerService.ensureChannel(this)
        ServerController.init(this)
    }
}
