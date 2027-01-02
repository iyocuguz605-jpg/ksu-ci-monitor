package com.example.ksucimonitor

import android.app.Application
import com.google.android.material.color.DynamicColors

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        // Material You 动态取色（Android 12+ 生效，低版本自动回退到主题色）
        DynamicColors.applyToActivitiesIfAvailable(this)
        // 供 KsuChecker 缓存 release 信息（减少 API 请求）
        KsuChecker.appContext = applicationContext
    }
}
