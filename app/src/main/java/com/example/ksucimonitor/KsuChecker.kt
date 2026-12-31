package com.example.ksucimonitor

import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

object KsuChecker {

    data class Result(
        val version: String,
        val versionCode: Int?,
        val sha: String,
        val shortSha: String,
        val message: String,
        val date: String,
        val commitUrl: String
    )

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private const val BASE = "https://api.github.com/repos/tiann/KernelSU"

    fun check(): Result {
        // 1. 最新 release，拿 tag 和正式版 versionCode
        val relJson = JSONObject(get("$BASE/releases/latest"))
        val tag = relJson.getString("tag_name")
        var baseVc: Int? = null
        val assets = relJson.optJSONArray("assets")
        if (assets != null) {
            for (i in 0 until assets.length()) {
                val name = assets.getJSONObject(i).getString("name")
                val m = Regex("_(\\d+)-release\\.apk$").find(name)
                if (m != null) {
                    baseVc = m.groupValues[1].toIntOrNull()
                    break
                }
            }
        }

        // 2. 最新 commit
        val commits = JSONArray(get("$BASE/commits?per_page=1"))
        val c = commits.getJSONObject(0)
        val sha = c.getString("sha")
        val shortSha = sha.take(8)
        val message = c.getJSONObject("commit").getString("message")
        val date = c.getJSONObject("commit").getJSONObject("author").getString("date")
        val commitUrl = c.getString("html_url")

        // 3. 距 tag 的提交数
        val cmp = JSONObject(get("$BASE/compare/$tag...$sha"))
        val aheadBy = cmp.getInt("ahead_by")

        val version = if (aheadBy == 0) tag else "$tag-$aheadBy-g$shortSha"
        val versionCode = baseVc?.let { it + aheadBy }

        return Result(version, versionCode, sha, shortSha, message, date, commitUrl)
    }

    private fun get(url: String): String {
        Log.i("KsuCIMonitor", "GET $url")
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "KsuCIMonitor")
            .build()
        client.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw RuntimeException("HTTP ${resp.code} for $url")
            }
            val body = resp.body?.string() ?: throw RuntimeException("empty body")
            Log.i("KsuCIMonitor", "OK $url (${body.length} chars)")
            return body
        }
    }
}
