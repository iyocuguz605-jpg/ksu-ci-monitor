package com.example.ksucimonitor

import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

object ApkDownloader {

    private const val TAG = "KsuCIMonitor"
    private const val BASE = "https://api.github.com/repos/tiann/KernelSU"

    // nightly.link 匿名下载 GitHub Actions 产物，无需 token
    private const val DOWNLOAD_URL =
        "https://nightly.link/tiann/KernelSU/workflows/build-manager/main/manager.zip"

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    /**
     * @param sha256 下载的产物 zip 的 SHA-256（小写十六进制）
     * @param verified true=与 GitHub artifacts digest 一致；null=未能获取 digest 无法校验
     */
    data class Apk(
        val bytes: ByteArray,
        val fileName: String,
        val sha256: String = "",
        val verified: Boolean? = null
    )

    /**
     * 查询 main 分支最新一次成功的 "Build Manager" 构建对应的 commit sha。
     * 匿名 API，无需 token。
     */
    fun getLatestBuiltSha(): String? {
        val url = "$BASE/actions/runs?branch=main&status=success&per_page=50"
        val obj = JSONObject(get(url))
        val runs = obj.getJSONArray("workflow_runs")
        for (i in 0 until runs.length()) {
            val run = runs.getJSONObject(i)
            if (run.getString("name") == "Build Manager") {
                return run.getString("head_sha")
            }
        }
        return null
    }

    fun downloadLatest(onProgress: (String) -> Unit, onPercent: (Int) -> Unit = {}): Apk {
        onProgress("下载中（约 15MB）…")
        val zipBytes = downloadZip(onPercent)

        val sha = sha256Hex(zipBytes)
        Log.i(TAG, "downloaded sha256=$sha")

        onProgress("校验 SHA256…")
        var verified: Boolean? = null
        try {
            val expected = expectedManagerDigests()
            if (expected.isNotEmpty()) {
                verified = expected.contains(sha)
                if (verified == false) {
                    throw RuntimeException("SHA256 校验失败\n下载: ${sha.take(16)}…\n官方: ${expected.first().take(16)}…")
                }
                Log.i(TAG, "SHA256 verified OK")
            } else {
                Log.w(TAG, "no digest found, skip verify")
            }
        } catch (e: RuntimeException) {
            if (e.message?.startsWith("SHA256 校验失败") == true) throw e
            Log.w(TAG, "digest check skipped: ${e.message}")
        }

        onProgress("解压中…")
        val (apkBytes, fileName) = extractApk(zipBytes)
        return Apk(apkBytes, fileName, sha, verified)
    }

    /**
     * 收集最近几个成功 Build Manager 构建中 manager 产物的 digest（sha256）。
     * 兼容 nightly.link 返回「最新成功构建」而监测到的是新 commit 的情况。
     */
    private fun expectedManagerDigests(): Set<String> {
        val digests = HashSet<String>()
        val runsUrl = "$BASE/actions/runs?branch=main&status=success&per_page=20"
        val runs = JSONObject(get(runsUrl)).getJSONArray("workflow_runs")
        var checked = 0
        for (i in 0 until runs.length()) {
            if (checked >= 3) break
            val run = runs.getJSONObject(i)
            if (run.getString("name") != "Build Manager") continue
            checked++
            val runId = run.getLong("id")
            val arts = JSONObject(get("$BASE/actions/runs/$runId/artifacts?per_page=100"))
                .getJSONArray("artifacts")
            for (j in 0 until arts.length()) {
                val a = arts.getJSONObject(j)
                val name = a.getString("name")
                if (name == "manager" || name == "manager-gradle") {
                    val d = a.optString("digest")
                    if (d.startsWith("sha256:")) {
                        digests.add(d.removePrefix("sha256:").lowercase())
                    }
                }
            }
            if (digests.isNotEmpty()) break
        }
        return digests
    }

    private fun sha256Hex(data: ByteArray): String {
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest(data).joinToString("") { "%02x".format(it) }
    }

    private fun downloadZip(onPercent: (Int) -> Unit): ByteArray {
        val request = Request.Builder()
            .url(DOWNLOAD_URL)
            .header("User-Agent", "KsuCIMonitor")
            .build()
        client.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw RuntimeException("下载失败 HTTP ${resp.code}")
            }
            val body = resp.body ?: throw RuntimeException("响应无内容")
            val input = body.byteStream()
            val total = body.contentLength()
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var read = 0L
            var lastPct = -1
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                read += n
                if (total > 0) {
                    val pct = (read * 100 / total).toInt()
                    if (pct != lastPct) {
                        lastPct = pct
                        onPercent(pct)
                    }
                }
            }
            return out.toByteArray()
        }
    }

    private fun extractApk(zipBytes: ByteArray): Pair<ByteArray, String> {
        val tmp = File.createTempFile("ksu_artifact", ".zip")
        try {
            FileOutputStream(tmp).use { it.write(zipBytes) }
            ZipFile(tmp).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val e = entries.nextElement()
                    if (!e.isDirectory && e.name.endsWith(".apk")) {
                        val fileName = File(e.name).name
                        return Pair(zip.getInputStream(e).use { it.readBytes() }, fileName)
                    }
                }
            }
        } finally {
            tmp.delete()
        }
        throw RuntimeException("产物中未找到 APK")
    }

    private fun get(url: String): String {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "KsuCIMonitor")
            .build()
        client.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw RuntimeException("HTTP ${resp.code} for $url")
            }
            return resp.body!!.string()
        }
    }
}
