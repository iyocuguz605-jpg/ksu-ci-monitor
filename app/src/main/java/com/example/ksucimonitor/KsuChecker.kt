package com.example.ksucimonitor

import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

object KsuChecker {

    /** App 启动时设置，用于缓存 release 信息（省 API 配额） */
    @Volatile
    var appContext: android.content.Context? = null

    data class Commit(val shortSha: String, val title: String, val author: String)

    data class Result(
        val version: String,
        val versionCode: Int?,
        val sha: String,
        val shortSha: String,
        val message: String,
        val date: String,
        val commitUrl: String,
        val commits: List<Commit> = emptyList(),
        /** true = API 限流后走 Atom 备用通道拿到的结果（版本号里没有提交数） */
        val viaAtom: Boolean = false
    )

    private const val BASE = "https://api.github.com/repos/tiann/KernelSU"
    private const val WEB = "https://github.com/tiann/KernelSU"

    fun check(branch: String = "main"): Result {
        return try {
            checkApi(branch)
        } catch (e: GhClient.RateLimitedException) {
            Log.w("KsuCIMonitor", "API rate limited, fallback to atom feed")
            checkAtom(branch)
        }
    }

    private fun checkApi(branch: String): Result {
        // 1. 最新 release，拿 tag 和正式版 versionCode（12 小时缓存，省 API 配额）
        val cached = readReleaseCache()
        val tag: String
        var baseVc: Int? = null
        if (cached != null && System.currentTimeMillis() - cached.second < 12 * 3600_000L) {
            tag = cached.first.first
            baseVc = cached.first.second
        } else {
            val relJson = JSONObject(get("$BASE/releases/latest"))
            tag = relJson.getString("tag_name")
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
            writeReleaseCache(tag, baseVc)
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

    /**
     * 非 API 备用通道（不受 GitHub API 60 次/小时限流）：
     *  - releases.atom 拿最新 tag
     *  - commits/<branch>.atom 拿最新提交
     * ahead_by 拿不到，所以版本号用 `tag-g短SHA` 形式。
     */
    private fun checkAtom(branch: String): Result {
        val relXml = getRaw("$WEB/releases.atom", "application/atom+xml")
        val tag = entryTitles(relXml).firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw RuntimeException("限流中，且备用通道拿不到 tag")

        val commitXml = getRaw("$WEB/commits/$branch.atom", "application/atom+xml")
        val first = firstEntry(commitXml) ?: throw RuntimeException("限流中，且备用通道拿不到提交")
        val sha = Regex("Grit::Commit/([0-9a-f]{40})").find(first)?.groupValues?.get(1)
            ?: throw RuntimeException("备用通道解析提交失败")
        val shortSha = sha.take(8)
        val title = Regex("<title>\\s*(.*?)\\s*</title>", RegexOption.DOT_MATCHES_ALL)
            .find(first)?.groupValues?.get(1)?.trim().orEmpty()
        val updated = Regex("<updated>(.*?)</updated>").find(first)?.groupValues?.get(1) ?: ""
        val author = Regex("<name>(.*?)</name>").find(first)?.groupValues?.get(1)?.trim().orEmpty()
        val commitUrl = Regex("href=\"(https://github.com/tiann/KernelSU/commit/[0-9a-f]+)\"")
            .find(first)?.groupValues?.get(1) ?: "$WEB/commit/$sha"

        return Result(
            version = "$tag-g$shortSha",
            versionCode = null,
            sha = sha,
            shortSha = shortSha,
            message = title,
            date = updated,
            commitUrl = commitUrl,
            commits = listOf(Commit(shortSha, title, author)),
            viaAtom = true
        )
    }

    private fun entryTitles(xml: String): List<String> {
        val out = ArrayList<String>()
        val entryRe = Regex("<entry>(.*?)</entry>", RegexOption.DOT_MATCHES_ALL)
        val titleRe = Regex("<title>(.*?)</title>", RegexOption.DOT_MATCHES_ALL)
        for (m in entryRe.findAll(xml)) {
            val t = titleRe.find(m.groupValues[1])?.groupValues?.get(1)?.trim() ?: continue
            out.add(t)
        }
        return out
    }

    private fun firstEntry(xml: String): String? =
        Regex("<entry>(.*?)</entry>", RegexOption.DOT_MATCHES_ALL)
            .find(xml)?.groupValues?.get(1)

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

    private fun get(url: String): String = GhClient.get(url)

    // ---- release 信息缓存（12 小时），减少 API 请求次数 ----

    private fun readReleaseCache(): Pair<Pair<String, Int?>, Long>? {
        val ctx = appContext ?: return null
        val s = ctx.getSharedPreferences("ksu_ci", android.content.Context.MODE_PRIVATE)
            .getString("rel_cache", null) ?: return null
        return try {
            val o = JSONObject(s)
            val tag = o.optString("tag")
            if (tag.isEmpty()) return null
            val vc = o.optInt("vc", -1).let { if (it < 0) null else it }
            Pair(Pair(tag, vc), o.optLong("ts", 0L))
        } catch (e: Exception) {
            null
        }
    }

    private fun writeReleaseCache(tag: String, baseVc: Int?) {
        val ctx = appContext ?: return
        val o = JSONObject()
        o.put("tag", tag)
        o.put("vc", baseVc ?: -1)
        o.put("ts", System.currentTimeMillis())
        ctx.getSharedPreferences("ksu_ci", android.content.Context.MODE_PRIVATE)
            .edit().putString("rel_cache", o.toString()).apply()
    }

    /** 直连 HTML/Atom（非 API，不受限流）。 */
    private fun getRaw(url: String, accept: String): String {
        Log.i("KsuCIMonitor", "GET(raw) $url")
        val client = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
        val request = Request.Builder()
            .url(url)
            .header("Accept", accept)
            .header("User-Agent", "KsuCIMonitor")
            .build()
        client.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw RuntimeException("HTTP ${resp.code} for $url")
            }
            return resp.body?.string() ?: throw RuntimeException("empty body")
        }
    }
}
