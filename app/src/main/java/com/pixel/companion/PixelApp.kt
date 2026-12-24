package com.pixel.companion

import android.app.Application

class PixelApp : Application() {
    lateinit var core: PixelCore
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        core = PixelCore(this)
    }

    companion object { lateinit var instance: PixelApp }
}
