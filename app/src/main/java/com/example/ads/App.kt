package com.example.ads

import android.app.Application
import com.example.ads.ads.AppAdManager

class App : Application() {

    lateinit var ads: AppAdManager
        private set

    override fun onCreate() {
        super.onCreate()
        ads = AppAdManager(this).also { it.start() }
    }
}