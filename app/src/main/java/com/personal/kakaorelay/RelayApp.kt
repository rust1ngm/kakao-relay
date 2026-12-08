package com.personal.kakaorelay

import android.app.Application

class RelayApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Relay.init(this)
    }
}
