package com.example.ksucimonitor

import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.util.concurrent.TimeUnit

/** GitHub API 客户端：统一处理限流、可选的 PAT（提高限额）。 */
object GhClient {

    private const val TAG = "KsuCIMonitor"

    @Volatile
    var token: String? = null

    /** 上次收到的限流信息（epoch 秒），用于给用户明确提示。 */
    @Volatile
    var rateLimitReset: Long = 0L

    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    class RateLimitedException(val resetEpochSeconds: Long) :
        RuntimeException("API 限流")

    fun get(url: String, accept: String = "application/vnd.github+json"): String {
        Log.i(TAG, "GET $url")
        val req = Request.Builder()
            .url(url)
            .header("Accept", accept)
            .header("User-Agent", "KsuCIMonitor")
            .apply { token?.takeIf { it.isNotBlank() }?.let { header("Authorization", "Bearer $it") } }
            .build()
        client.newCall(req).execute().use { resp ->
            if (resp.code == 403 || resp.code == 429) {
                val remaining = resp.header("X-RateLimit-Remaining")
                val reset = resp.header("X-RateLimit-Reset")?.toLongOrNull()
                if (reset != null && (remaining == "0" || resp.code == 429 || true)) {
                    rateLimitReset = reset
                    throw RateLimitedException(reset)
                }
            }
            if (!resp.isSuccessful) {
                throw RuntimeException("HTTP ${resp.code} for $url")
            }
            return resp.body?.string() ?: throw RuntimeException("empty body")
        }
    }

    /** 把限流恢复时间格式化为「约 X 分钟」，用于提示。 */
    fun resetHint(resetEpochSeconds: Long): String {
        val left = resetEpochSeconds - System.currentTimeMillis() / 1000
        if (left <= 0) return "即将恢复"
        val min = (left + 59) / 60
        return if (min >= 60) "约 ${(min + 59) / 60} 小时" else "约 $min 分钟"
    }
}
