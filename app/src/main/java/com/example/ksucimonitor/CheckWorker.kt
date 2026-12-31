package com.example.ksucimonitor

import android.content.Context
import androidx.work.Worker
import androidx.work.WorkerParameters

class CheckWorker(context: Context, params: WorkerParameters) : Worker(context, params) {

    override fun doWork(): Result {
        val prefs = applicationContext.getSharedPreferences("ksu_ci", Context.MODE_PRIVATE)
        return try {
            val r = KsuChecker.check()
            val lastSha = prefs.getString("last_sha", null)
            prefs.edit()
                .putString("last_sha", r.sha)
                .putLong("last_check", System.currentTimeMillis())
                .apply()
            if (lastSha != null && lastSha != r.sha) {
                NotifyHelper.notifyUpdate(applicationContext, r)
            }
            Result.success()
        } catch (e: Exception) {
            Result.retry()
        }
    }
}
