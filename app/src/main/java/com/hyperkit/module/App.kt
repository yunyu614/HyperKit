package com.hyperkit.module

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import com.hyperkit.module.data.SettingsStore
import com.hyperkit.module.data.XposedPrefs

class App : Application() {
    lateinit var settings: SettingsStore
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        settings = SettingsStore(this)
        createChannels()
        // 启动时同步一次 XposedPrefs，确保首次安装后 Xposed 端可读到默认配置
        runCatching { XposedPrefs.write(settings) }
    }

    private fun createChannels() {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_INSTALL, getString(R.string.channel_install), NotificationManager.IMPORTANCE_HIGH).apply {
                description = getString(R.string.channel_install_desc)
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_BACKGROUND, getString(R.string.channel_background), NotificationManager.IMPORTANCE_LOW).apply {
                description = getString(R.string.channel_background_desc)
                setShowBadge(false)
            },
        )
    }

    companion object {
        const val CHANNEL_INSTALL = "install"
        const val CHANNEL_BACKGROUND = "background"
        lateinit var instance: App
            private set
        val packageName: String get() = instance.packageName
    }
}
