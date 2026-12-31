package com.example.ksucimonitor

import android.content.Context
import androidx.work.Worker
import androidx.work.WorkerParameters

class CheckWorker(context: Context, params: WorkerParameters) : Worker(context, params) {

    override fun doWork(): Result {
        val prefs = applicationContext.getSharedPreferences("ksu_ci", Context.MODE_PRIVATE)
        val branch = prefs.getString("branch", "main") ?: "main"
        return try {
            val r = KsuChecker.check(branch)
            val key = "last_sha_$branch"
            val lastSha = prefs.getString(key, null)
            prefs.edit()
                .putString(key, r.sha)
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
