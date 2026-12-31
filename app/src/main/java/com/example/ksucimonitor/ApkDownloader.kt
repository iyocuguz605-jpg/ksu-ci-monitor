package com.example.ksucimonitor

import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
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

    data class Apk(val bytes: ByteArray, val fileName: String)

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

        onProgress("解压中…")
        val (apkBytes, fileName) = extractApk(zipBytes)
        return Apk(apkBytes, fileName)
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
