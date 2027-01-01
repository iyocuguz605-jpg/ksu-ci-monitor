package com.example.ksucimonitor

import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** 本应用自身仓库的更新检查 / 更新日志（GitHub Releases）。 */
object UpdateChecker {

    private const val TAG = "KsuCIMonitor"
    const val REPO_URL = "https://github.com/iyocuguz605-jpg/ksu-ci-monitor"
    private const val BASE = "https://api.github.com/repos/iyocuguz605-jpg/ksu-ci-monitor"

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    data class Release(
        val tag: String,
        val name: String,
        val body: String,
        val publishedAt: String,
        val htmlUrl: String,
        val prerelease: Boolean
    )

    data class UpdateInfo(
        val latest: Release,
        val hasUpdate: Boolean
    )

    /** 比较语义化版本（忽略 v 前缀与 -suffix），返回 true 表示 remote 比 local 新。 */
    fun isNewer(local: String, remote: String): Boolean {
        fun parse(v: String): List<Int> =
            v.removePrefix("v").substringBefore('-').split('.').mapNotNull { it.toIntOrNull() }
        val a = parse(local)
        val b = parse(remote)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (y > x) return true
            if (y < x) return false
        }
        return false
    }

    /** 拉取全部 Release 作为更新日志。 */
    fun releases(): List<Release> {
        val arr = JSONArray(get("$BASE/releases?per_page=30"))
        val out = ArrayList<Release>(arr.length())
        for (i in 0 until arr.length()) {
            out.add(parse(arr.getJSONObject(i)))
        }
        return out
    }

    /** 检查最新 Release 是否比当前版本新。 */
    fun checkLatest(currentVersion: String): UpdateInfo {
        val latest = parse(JSONObject(get("$BASE/releases/latest")))
        return UpdateInfo(latest, isNewer(currentVersion, latest.tag))
    }

    private fun parse(o: JSONObject): Release = Release(
        tag = o.optString("tag_name"),
        name = o.optString("name"),
        body = o.optString("body"),
        publishedAt = o.optString("published_at"),
        htmlUrl = o.optString("html_url"),
        prerelease = o.optBoolean("prerelease")
    )

    private fun get(url: String): String {
        Log.i(TAG, "GET $url")
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "KsuCIMonitor")
            .build()
        client.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) throw RuntimeException("HTTP ${resp.code}")
            return resp.body?.string() ?: throw RuntimeException("empty body")
        }
    }
}
