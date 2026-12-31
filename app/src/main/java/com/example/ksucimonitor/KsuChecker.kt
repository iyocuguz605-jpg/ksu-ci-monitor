package com.example.ksucimonitor

import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

object KsuChecker {

    data class Commit(val shortSha: String, val title: String, val author: String)

    data class Result(
        val version: String,
        val versionCode: Int?,
        val sha: String,
        val shortSha: String,
        val message: String,
        val date: String,
        val commitUrl: String,
        val commits: List<Commit> = emptyList()
    )

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private const val BASE = "https://api.github.com/repos/tiann/KernelSU"

    fun check(branch: String = "main"): Result {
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

        // 2. 最新 commit（按所选分支）
        val commits = JSONArray(get("$BASE/commits?sha=$branch&per_page=1"))
        val c = commits.getJSONObject(0)
        val sha = c.getString("sha")
        val shortSha = sha.take(8)
        val message = c.getJSONObject("commit").getString("message")
        val date = c.getJSONObject("commit").getJSONObject("author").getString("date")
        val commitUrl = c.getString("html_url")

        // 3. 距 tag 的提交数 + 自 tag 以来的提交列表
        val cmp = JSONObject(get("$BASE/compare/$tag...$sha"))
        val aheadBy = cmp.getInt("ahead_by")
        val commitList = parseCommits(cmp)

        val version = if (aheadBy == 0) tag else "$tag-$aheadBy-g$shortSha"
        val versionCode = baseVc?.let { it + aheadBy }

        return Result(version, versionCode, sha, shortSha, message, date, commitUrl, commitList)
    }

    /** 两个 commit 之间的提交列表（old → new），用于展示"本次更新内容"。 */
    fun commitsBetween(oldSha: String, newSha: String): List<Commit> {
        val cmp = JSONObject(get("$BASE/compare/$oldSha...$newSha"))
        return parseCommits(cmp)
    }

    private fun parseCommits(cmp: JSONObject): List<Commit> {
        val arr = cmp.optJSONArray("commits") ?: return emptyList()
        val list = ArrayList<Commit>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val sha = o.getString("sha").take(8)
            val body = o.getJSONObject("commit")
            val msg = body.getString("message").lineSequence().firstOrNull()?.trim().orEmpty()
            val author = body.optJSONObject("author")?.optString("name").orEmpty()
            list.add(Commit(sha, msg, author))
        }
        return list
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
