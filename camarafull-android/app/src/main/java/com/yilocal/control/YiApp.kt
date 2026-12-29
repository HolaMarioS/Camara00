package com.yilocal.control

import android.app.Application

class YiApp : Application() {
    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    companion object {
        lateinit var instance: YiApp
            private set
    }
}
