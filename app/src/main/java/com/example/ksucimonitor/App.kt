package com.example.ksucimonitor

import android.app.Application
import com.google.android.material.color.DynamicColors

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        // Material You 动态取色（Android 12+ 生效，低版本自动回退到主题色）
        DynamicColors.applyToActivitiesIfAvailable(this)
        // 载入用户配置的 GitHub Token（可选，提高 API 限额）
        val t = getSharedPreferences("ksu_ci", MODE_PRIVATE).getString("gh_token", null)
        GhClient.token = t?.takeIf { it.isNotBlank() }
    }
}
