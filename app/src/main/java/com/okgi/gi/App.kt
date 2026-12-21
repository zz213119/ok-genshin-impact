package com.okgi.gi

import android.app.Application
import android.content.Context
import android.os.Build
import com.okgi.gi.core.GiConfig
import com.okgi.gi.core.LogBus
import com.okgi.gi.vision.TemplateLibrary
import org.lsposed.hiddenapibypass.HiddenApiBypass
import org.opencv.android.OpenCVLoader
import rikka.shizuku.ShizukuProvider

class App : Application() {

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { HiddenApiBypass.addHiddenApiExemptions("") }
                .onFailure { LogBus.w("App", "hidden api bypass failed: ${it.javaClass.simpleName}") }
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        GiConfig.init(this)
        runCatching { ShizukuProvider.enableMultiProcessSupport(true) }
        TemplateLibrary.init(this)
        val ok = runCatching { OpenCVLoader.initLocal() }.getOrDefault(false)
        LogBus.i("App", "OpenCV init=$ok sdk=${Build.VERSION.SDK_INT} abi=${Build.SUPPORTED_ABIS.joinToString()}")
    }

    companion object {
        lateinit var instance: App
            private set
    }
}