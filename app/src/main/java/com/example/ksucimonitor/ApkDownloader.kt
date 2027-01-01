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

    /** 可切换的分支 */
    val BRANCHES = listOf("main", "dev")

    /** 可下载的产物（name 与 CI artifact 名称一致） */
    data class Artifact(val id: String, val label: String, val isApk: Boolean)

    val ARTIFACTS = listOf(
        Artifact("manager", "manager APK", true),
        Artifact("aarch64-android12-5.10-lkm", "LKM · aarch64 android12-5.10", false),
        Artifact("aarch64-android13-5.10-lkm", "LKM · aarch64 android13-5.10", false),
        Artifact("aarch64-android13-5.15-lkm", "LKM · aarch64 android13-5.15", false),
        Artifact("aarch64-android14-5.15-lkm", "LKM · aarch64 android14-5.15", false),
        Artifact("aarch64-android14-6.1-lkm", "LKM · aarch64 android14-6.1", false),
        Artifact("aarch64-android15-6.6-lkm", "LKM · aarch64 android15-6.6", false),
        Artifact("aarch64-android16-6.12-lkm", "LKM · aarch64 android16-6.12", false),
        Artifact("aarch64-android17-6.18-kg5-lkm", "LKM · aarch64 android17-6.18-kg5", false),
        Artifact("aarch64-android17-6.18-kg6-lkm", "LKM · aarch64 android17-6.18-kg6", false)
    )

    fun artifactById(id: String): Artifact =
        ARTIFACTS.firstOrNull { it.id == id } ?: ARTIFACTS[0]

    /** 网络模式：VPN = 用户自行开启代理，走 github.com 直链；NORMAL = 不走代理，走 API/镜像通道 */
    enum class NetMode { VPN, NORMAL }

    /** KernelSU 正式发行版（可从 GitHub Releases 下载任意版本） */
    data class KsuRelease(
        val tag: String,
        val name: String,
        val date: String,
        val apkUrl: String,
        val apkName: String,
        val assetId: Long = 0
    )

    /** 列出 KernelSU 所有正式发行版（带 APK 的）。匿名 API，限流时自动回退 Atom。 */
    fun ksuReleases(): List<KsuRelease> {
        return try {
            ksuReleasesApi()
        } catch (e: GhClient.RateLimitedException) {
            Log.w(TAG, "API rate limited, fallback to atom feed")
            ksuReleasesAtom()
        }
    }

    private fun ksuReleasesApi(): List<KsuRelease> {
        val arr = org.json.JSONArray(get("$BASE/releases?per_page=100"))
        val out = ArrayList<KsuRelease>(arr.length())
        for (i in 0 until arr.length()) {
            val rel = arr.getJSONObject(i)
            val tag = rel.optString("tag_name")
            val assets = rel.optJSONArray("assets") ?: continue
            var apkUrl = ""
            var apkName = ""
            var assetId = 0L
            for (j in 0 until assets.length()) {
                val a = assets.getJSONObject(j)
                val n = a.optString("name")
                if (n.endsWith(".apk")) {
                    apkUrl = a.optString("browser_download_url")
                    apkName = n
                    assetId = a.optLong("id")
                    break
                }
            }
            if (apkUrl.isNotEmpty()) {
                out.add(
                    KsuRelease(
                        tag = tag,
                        name = rel.optString("name"),
                        date = rel.optString("published_at").take(10),
                        apkUrl = apkUrl,
                        apkName = apkName,
                        assetId = assetId
                    )
                )
            }
        }
        return out
    }

    /** 非 API 回退：解析 releases.atom（不受 API 限流）。APK 链接留到下载时再解析。 */
    private fun ksuReleasesAtom(): List<KsuRelease> {
        val xml = GhClient.get(
            "https://github.com/tiann/KernelSU/releases.atom",
            accept = "application/atom+xml"
        )
        val out = ArrayList<KsuRelease>()
        val entryRe = Regex("<entry>(.*?)</entry>", RegexOption.DOT_MATCHES_ALL)
        val titleRe = Regex("<title>(.*?)</title>")
        val updatedRe = Regex("<updated>(.*?)</updated>")
        for (m in entryRe.findAll(xml)) {
            val e = m.groupValues[1]
            val tag = titleRe.find(e)?.groupValues?.get(1)?.trim() ?: continue
            val date = updatedRe.find(e)?.groupValues?.get(1)?.take(10) ?: ""
            if (tag.isEmpty()) continue
            out.add(
                KsuRelease(
                    tag = tag,
                    name = tag,
                    date = date,
                    apkUrl = "",       // 下载时解析
                    apkName = "",
                    assetId = 0L
                )
            )
        }
        return out
    }

    /** 从 expanded_assets 页面解析某个 tag 的 APK 下载链接（非 API，不受限流）。 */
    private fun resolveApkFromHtml(tag: String): Pair<String, String>? {
        val html = GhClient.get(
            "https://github.com/tiann/KernelSU/releases/expanded_assets/$tag",
            accept = "text/html"
        )
        val re = Regex("href=\"(/tiann/KernelSU/releases/download/[^\"]+\\.apk)\"")
        val path = re.find(html)?.groupValues?.get(1) ?: return null
        val url = "https://github.com$path"
        val name = path.substringAfterLast('/')
        return Pair(url, name)
    }

    /**
     * 下载指定 release 的 APK。
     *  - NORMAL（普通模式，用户不开 VPN）：走 API asset 接口（302 → release-assets.githubusercontent.com）
     *  - VPN（用户自行开启 VPN）：走 browser_download_url 的 github.com 直链
     * 两条通道互为回退，任何一条失败都会换另一条再试。
     */
    fun downloadReleaseApk(
        rel: KsuRelease,
        mode: NetMode,
        onProgress: (String) -> Unit,
        onPercent: (Int) -> Unit = {}
    ): Apk {
        onProgress("下载中…")
        // atom 回退拿到的条目没有 apkUrl，先解析
        var rel = rel
        if (rel.apkUrl.isEmpty() || rel.apkName.isEmpty()) {
            val resolved = resolveApkFromHtml(rel.tag)
            if (resolved != null) {
                rel = rel.copy(apkUrl = resolved.first, apkName = resolved.second)
            }
        }
        val apiUrl = if (rel.assetId != 0L) "$BASE/releases/assets/${rel.assetId}" else null
        val urls = ArrayList<String>()
        if (mode == NetMode.VPN) {
            urls.add(rel.apkUrl)
            apiUrl?.let { urls.add(it) }
        } else {
            apiUrl?.let { urls.add(it) }
            urls.add(rel.apkUrl)
        }

        var lastError: Exception? = null
        for ((index, url) in urls.withIndex()) {
            // 每个地址最多试 2 次，网络抖动时多一次机会
            for (attempt in 1..2) {
                try {
                    val accept = if (url.contains("/releases/assets/")) "application/octet-stream" else null
                    // 优先并行分片（6 连接），服务端不支持 Range 时回退单连接
                    val bytes = try {
                        downloadParallel(url, accept ?: "", onPercent)
                    } catch (e: Exception) {
                        Log.w(TAG, "parallel download failed: ${e.message}")
                        null
                    } ?: downloadZip(url, onPercent, if (accept == null) null else accept)
                    val sha = sha256Hex(bytes)
                    onProgress("解压中…")
                    return Apk(bytes, rel.apkName, sha, null)
                } catch (e: Exception) {
                    lastError = e
                    Log.w(TAG, "release download url#$index attempt#$attempt failed: ${e.message}")
                }
            }
        }
        throw lastError ?: RuntimeException("下载失败")
    }

    /**
     * 并行分片下载（HTTP Range）。可用时返回完整字节；服务端不支持 Range 时返回 null。
     * 6 个连接同时拉取，实测比单连接快 6 倍左右。
     */
    private fun downloadParallel(
        url: String,
        accept: String,
        onPercent: (Int) -> Unit
    ): ByteArray? {
        // 用 HEAD 探测大小与是否支持 Range（比 Range:0-0 更通用）
        val head = Request.Builder()
            .url(url)
            .head()
            .header("User-Agent", "KsuCIMonitor")
            .apply { if (accept.isNotEmpty()) header("Accept", accept) }
            .build()
        val total: Long
        val directUrl: String
        client.newCall(head).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val ar = resp.header("Accept-Ranges")
            if (ar == null || !ar.contains("bytes", ignoreCase = true)) return null
            total = resp.header("Content-Length")?.toLongOrNull() ?: return null
            if (total <= 0) return null
            directUrl = resp.request.url.toString()
        }

        val n = 6
        val chunk = (total + n - 1) / n
        val parts = arrayOfNulls<ByteArray>(n)
        val done = java.util.concurrent.atomic.AtomicLong(0)
        val err = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)
        val threads = (0 until n).map { i ->
            Thread {
                try {
                    val start = i * chunk
                    if (start >= total) {
                        parts[i] = ByteArray(0)
                        return@Thread
                    }
                    val end = minOf(start + chunk - 1, total - 1)
                    val req = Request.Builder()
                        .url(directUrl)
                        .header("User-Agent", "KsuCIMonitor")
                        .header("Range", "bytes=$start-$end")
                        .build()
                    client.newCall(req).execute().use { resp ->
                        if (resp.code != 206 && resp.code != 200) {
                            throw RuntimeException("HTTP ${resp.code}")
                        }
                        val input = resp.body?.byteStream() ?: throw RuntimeException("no body")
                        val out = ByteArrayOutputStream()
                        val buf = ByteArray(32 * 1024)
                        var lastPct = -1
                        while (true) {
                            val r = input.read(buf)
                            if (r < 0) break
                            out.write(buf, 0, r)
                            val d = done.addAndGet(r.toLong())
                            val pct = (d * 100 / total).toInt().coerceIn(0, 100)
                            if (pct != lastPct) {
                                lastPct = pct
                                onPercent(pct)
                            }
                        }
                        parts[i] = out.toByteArray()
                    }
                } catch (t: Throwable) {
                    err.compareAndSet(null, t)
                }
            }
        }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        err.get()?.let { throw RuntimeException("分片下载失败: ${it.message}", it) }
        val out = ByteArrayOutputStream()
        for (p in parts) {
            out.write(p ?: throw RuntimeException("分片缺失"))
        }
        val data = out.toByteArray()
        return if (data.size.toLong() == total) data else null
    }



    private val dispatcher = okhttp3.Dispatcher().apply {
        maxRequests = 64
        maxRequestsPerHost = 16
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .dispatcher(dispatcher)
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

    /** 查询指定分支最新一次成功的 "Build Manager" 构建对应的 commit sha。匿名 API。 */
    fun getLatestBuiltSha(branch: String): String? {
        val url = "$BASE/actions/runs?branch=$branch&status=success&per_page=50"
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

    /** nightly.link 匿名下载 GitHub Actions 产物，无需 token */
    fun downloadUrl(branch: String, artifact: String): String =
        "https://nightly.link/tiann/KernelSU/workflows/build-manager/$branch/$artifact.zip"

    fun downloadLatest(
        branch: String,
        artifact: String,
        onProgress: (String) -> Unit,
        onPercent: (Int) -> Unit = {}
    ): Apk {
        onProgress("下载中…")
        val zipUrl = downloadUrl(branch, artifact)
        val zipBytes = try {
            downloadParallel(zipUrl, "", onPercent)
        } catch (e: Exception) {
            Log.w(TAG, "parallel download failed: ${e.message}")
            null
        } ?: downloadZip(zipUrl, onPercent)

        val sha = sha256Hex(zipBytes)
        Log.i(TAG, "downloaded sha256=$sha")

        onProgress("校验 SHA256…")
        var verified: Boolean? = null
        try {
            val expected = expectedDigests(branch, artifact)
            if (expected.isNotEmpty()) {
                verified = expected.contains(sha)
                if (verified == false) {
                    throw RuntimeException(
                        "SHA256 校验失败\n下载: ${sha.take(16)}…\n官方: ${expected.first().take(16)}…"
                    )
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
        val (bytes, fileName) = extract(zipBytes, artifactById(artifact).isApk)
        return Apk(bytes, fileName, sha, verified)
    }

    /**
     * 收集最近几个成功 Build Manager 构建中指定产物的 digest（sha256）。
     * 兼容 nightly.link 返回「最新成功构建」而监测到的是新 commit 的情况。
     */
    private fun expectedDigests(branch: String, artifact: String): Set<String> {
        val digests = HashSet<String>()
        val runsUrl = "$BASE/actions/runs?branch=$branch&status=success&per_page=20"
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
                val match = if (artifact == "manager") {
                    name == "manager" || name == "manager-gradle"
                } else {
                    name == artifact
                }
                if (match) {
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

    private fun downloadZip(
        url: String,
        onPercent: (Int) -> Unit,
        accept: String? = null
    ): ByteArray {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "KsuCIMonitor")
            .apply { if (accept != null) header("Accept", accept) }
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

    /** 解压产物：APK 取 *.apk，LKM 取 *.ko（或任一文件） */
    private fun extract(zipBytes: ByteArray, isApk: Boolean): Pair<ByteArray, String> {
        val tmp = File.createTempFile("ksu_artifact", ".zip")
        try {
            FileOutputStream(tmp).use { it.write(zipBytes) }
            ZipFile(tmp).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val e = entries.nextElement()
                    if (e.isDirectory) continue
                    val name = File(e.name).name
                    if (isApk && name.endsWith(".apk")) {
                        return Pair(zip.getInputStream(e).use { it.readBytes() }, name)
                    }
                    if (!isApk && name.endsWith(".ko")) {
                        return Pair(zip.getInputStream(e).use { it.readBytes() }, name)
                    }
                }
            }
        } finally {
            tmp.delete()
        }
        throw RuntimeException(if (isApk) "产物中未找到 APK" else "产物中未找到 .ko 文件")
    }

    private fun get(url: String): String = GhClient.get(url)
}
