package com.example.ksucimonitor

import android.Manifest
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.updatePadding
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {

    private lateinit var tvVersion: TextView
    private lateinit var tvVersionCode: TextView
    private lateinit var tvSha: TextView
    private lateinit var tvDate: TextView
    private lateinit var tvMessage: TextView
    private lateinit var tvLastCheck: TextView
    private lateinit var tvStatus: TextView
    private lateinit var tvChanges: TextView
    private lateinit var btnCheck: Button
    private lateinit var btnDownload: Button
    private lateinit var progress: ProgressBar
    private lateinit var spBranch: Spinner
    private lateinit var spArtifact: Spinner
    private lateinit var swVpn: com.google.android.material.materialswitch.MaterialSwitch
    private lateinit var tvVpnHint: TextView

    private val prefs by lazy { getSharedPreferences("ksu_ci", MODE_PRIVATE) }
    private var netMode: ApkDownloader.NetMode = ApkDownloader.NetMode.NORMAL
    private var lastCommitUrl: String? = null
    private var currentResult: KsuChecker.Result? = null
    private var currentCommits: List<KsuChecker.Commit> = emptyList()
    private var currentChangesLabel: String = "自最近 tag 以来的提交"
    private var currentBranch: String = "main"
    private var currentArtifact: String = "manager"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        // 沉浸全屏 + 挖孔安全区（内容延伸到系统栏后方，insets 控制内边距）
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        val ic = WindowInsetsControllerCompat(window, window.decorView)
        ic.isAppearanceLightStatusBars = true
        ic.isAppearanceLightNavigationBars = true
        applyInsets()
        playEnterAnimation()

        tvVersion = findViewById(R.id.tv_version)
        tvVersionCode = findViewById(R.id.tv_version_code)
        tvSha = findViewById(R.id.tv_sha)
        tvDate = findViewById(R.id.tv_date)
        tvMessage = findViewById(R.id.tv_message)
        tvLastCheck = findViewById(R.id.tv_last_check)
        tvStatus = findViewById(R.id.tv_status)
        tvChanges = findViewById(R.id.tv_changes)
        btnCheck = findViewById(R.id.btn_check)
        btnDownload = findViewById(R.id.btn_download)
        progress = findViewById(R.id.progress)
        spBranch = findViewById(R.id.sp_branch)
        spArtifact = findViewById(R.id.sp_artifact)
        swVpn = findViewById(R.id.sw_vpn)
        tvVpnHint = findViewById(R.id.tv_vpn_hint)
        val btnOpen = findViewById<Button>(R.id.btn_open)
        val btnAbout = findViewById<Button>(R.id.btn_about)
        val btnHistory = findViewById<Button>(R.id.btn_history)

        requestNotificationPermission()
        setupSelectors()
        loadCache()
        scheduleWorker()
        doCheck(fromUser = false)

        btnCheck.setOnClickListener { doCheck(fromUser = true) }
        btnDownload.setOnClickListener { onDownloadClick() }
        tvChanges.setOnClickListener { showChangesDialog() }
        btnHistory.setOnClickListener { showHistoryDialog() }
        btnAbout.setOnClickListener {
            startActivity(Intent(this, AboutActivity::class.java))
        }
        btnOpen.setOnClickListener {
            lastCommitUrl?.let { url ->
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            } ?: Toast.makeText(this, "暂无链接", Toast.LENGTH_SHORT).show()
        }
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33) {
            if (ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    100
                )
            }
        }
    }

    /** 挖孔安全区 + 系统栏 insets（保留 XML 里的基础内边距）。 */
    private fun applyInsets() {
        val root = findViewById<View>(R.id.main_root)
        val content = findViewById<View>(R.id.main_content)
        val density = resources.displayMetrics.density
        val basePadTopPx = (8 * density).toInt()
        val basePadBottomPx = (28 * density).toInt()
        val basePadSidePx = (20 * density).toInt()
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            content.updatePadding(
                top = basePadTopPx + bars.top,
                bottom = basePadBottomPx + bars.bottom,
                left = basePadSidePx + bars.left,
                right = basePadSidePx + bars.right
            )
            insets
        }
        ViewCompat.requestApplyInsets(root)
    }

    /** 120Hz 友好的进场动效：时间基准曲线，帧率无关。 */
    private fun playEnterAnimation() {
        val interpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
        val views = listOf(
            findViewById<View>(R.id.card_info),
            findViewById<View>(R.id.card_selectors),
            findViewById<View>(R.id.btn_check),
            findViewById<View>(R.id.btn_download),
            findViewById<View>(R.id.btn_open),
            findViewById<View>(R.id.btn_about)
        )
        views.forEachIndexed { index, view ->
            view.alpha = 0f
            view.translationY = 36f * resources.displayMetrics.density
            view.animate()
                .alpha(1f)
                .translationY(0f)
                .setStartDelay(index * 55L)
                .setDuration(320L)
                .setInterpolator(interpolator)
                .start()
        }
    }

    private fun loadCache() {
        val last = prefs.getLong("last_check", 0L)
        if (last > 0) {
            tvLastCheck.text = "上次检查：${formatTime(last)}"
        }
    }

    private fun scheduleWorker() {
        val request = PeriodicWorkRequestBuilder<CheckWorker>(30, TimeUnit.MINUTES).build()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            "ksu_check",
            ExistingPeriodicWorkPolicy.KEEP,
            request
        )
    }

    private fun setupSelectors() {
        currentBranch = prefs.getString("branch", "main") ?: "main"
        if (currentBranch !in ApkDownloader.BRANCHES) currentBranch = "main"
        currentArtifact = prefs.getString("artifact", "manager") ?: "manager"

        // 网络模式：VPN（用户自行开代理）/ 普通（不走代理）
        netMode = if (prefs.getBoolean("vpn_mode", false)) {
            ApkDownloader.NetMode.VPN
        } else {
            ApkDownloader.NetMode.NORMAL
        }
        swVpn.isChecked = netMode == ApkDownloader.NetMode.VPN
        tvVpnHint.text = getString(
            if (netMode == ApkDownloader.NetMode.VPN) R.string.vpn_hint_on else R.string.vpn_hint_off
        )
        swVpn.setOnCheckedChangeListener { _, checked ->
            netMode = if (checked) ApkDownloader.NetMode.VPN else ApkDownloader.NetMode.NORMAL
            prefs.edit().putBoolean("vpn_mode", checked).apply()
            tvVpnHint.text = getString(
                if (checked) R.string.vpn_hint_on else R.string.vpn_hint_off
            )
        }

        spBranch.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            ApkDownloader.BRANCHES
        )
        spBranch.setSelection(ApkDownloader.BRANCHES.indexOf(currentBranch))
        spBranch.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                val b = ApkDownloader.BRANCHES[pos]
                if (b != currentBranch) {
                    currentBranch = b
                    prefs.edit().putString("branch", b).apply()
                    doCheck(fromUser = true)
                }
            }

            override fun onNothingSelected(p: AdapterView<*>?) {}
        }

        val labels = ApkDownloader.ARTIFACTS.map { it.label }
        spArtifact.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            labels
        )
        val idx = ApkDownloader.ARTIFACTS.indexOfFirst { it.id == currentArtifact }
            .let { if (it < 0) 0 else it }
        currentArtifact = ApkDownloader.ARTIFACTS[idx].id
        spArtifact.setSelection(idx)
        spArtifact.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                currentArtifact = ApkDownloader.ARTIFACTS[pos].id
                prefs.edit().putString("artifact", currentArtifact).apply()
                updateDownloadButton()
            }

            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        updateDownloadButton()
    }

    private fun updateDownloadButton() {
        val a = ApkDownloader.artifactById(currentArtifact)
        btnDownload.text = if (a.isApk) "下载 APK" else "下载 LKM"
    }

    private fun doCheck(fromUser: Boolean) {
        btnCheck.isEnabled = false
        tvStatus.text = getString(R.string.checking)
        val branch = currentBranch
        Thread {
            try {
                val result = KsuChecker.check(branch)
                val lastSha = prefs.getString("last_sha_$branch", null)
                // 新版本：取上次看到 → 当前 之间的提交；否则展示自最近 tag 以来的提交
                var changes: List<KsuChecker.Commit> = result.commits
                var changesLabel = "自 ${tagOf(result)} 以来的提交"
                if (lastSha != null && lastSha != result.sha) {
                    changes = try {
                        KsuChecker.commitsBetween(lastSha, result.sha)
                    } catch (e: Exception) {
                        result.commits
                    }
                    changesLabel = "自 ${lastSha.take(8)} 起的更新"
                }
                runOnUiThread {
                    currentResult = result
                    currentCommits = changes
                    currentChangesLabel = changesLabel
                    display(result)
                    cacheResult(branch, result)
                    prefs.edit()
                        .putString("last_sha_$branch", result.sha)
                        .putLong("last_check", System.currentTimeMillis())
                        .apply()
                    tvLastCheck.text = "上次检查：${formatTime(System.currentTimeMillis())}"
                    tvStatus.text = "监测中（每 30 分钟）"
                    btnCheck.isEnabled = true
                    if (fromUser) {
                        when {
                            lastSha == null -> Toast.makeText(this, "已开始监测", Toast.LENGTH_SHORT).show()
                            lastSha != result.sha -> Toast.makeText(this, "检测到新版本！", Toast.LENGTH_SHORT).show()
                            else -> Toast.makeText(this, "已是最新版本", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("KsuCIMonitor", "check failed", e)
                val msg = friendlyError(e)
                runOnUiThread {
                    btnCheck.isEnabled = true
                    // 失败时回退到上次成功的缓存，避免界面全是「—」
                    val cached = readCachedResult(branch)
                    if (cached != null) {
                        currentResult = cached
                        currentCommits = cached.commits
                        display(cached)
                    }
                    tvStatus.text = msg
                    if (fromUser) {
                        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }.start()
    }

    /** 把 GitHub 错误翻译成用户能看懂的话（限流 / 网络 / 其他）。 */
    private fun friendlyError(e: Exception): String {
        return when {
            e is GhClient.RateLimitedException -> {
                val hint = GhClient.resetHint(e.resetEpochSeconds)
                "GitHub API 限流（匿名每小时 60 次），$hint 后恢复。可在「系统与关于」里配置 Token 提高限额（5000 次/小时）"
            }
            e.message?.contains("HTTP 403") == true -> "GitHub API 限流，请稍后重试"
            e.message?.contains("HTTP 429") == true -> "请求过于频繁，请稍后重试"
            else -> "检查失败：${e.message}"
        }
    }

    // ---- 结果缓存（限流/断网时仍能看到上次版本） ----

    private fun cacheResult(branch: String, r: KsuChecker.Result) {
        val o = org.json.JSONObject()
        o.put("version", r.version)
        o.put("versionCode", r.versionCode ?: -1)
        o.put("sha", r.sha)
        o.put("shortSha", r.shortSha)
        o.put("message", r.message)
        o.put("date", r.date)
        o.put("commitUrl", r.commitUrl)
        prefs.edit().putString("cache_$branch", o.toString()).apply()
    }

    private fun readCachedResult(branch: String): KsuChecker.Result? {
        val s = prefs.getString("cache_$branch", null) ?: return null
        return try {
            val o = org.json.JSONObject(s)
            val vc = o.optInt("versionCode", -1).let { if (it < 0) null else it }
            KsuChecker.Result(
                version = o.optString("version"),
                versionCode = vc,
                sha = o.optString("sha"),
                shortSha = o.optString("shortSha"),
                message = o.optString("message"),
                date = o.optString("date"),
                commitUrl = o.optString("commitUrl"),
                commits = emptyList()
            )
        } catch (e: Exception) {
            null
        }
    }

    private fun onDownloadClick() {
        if (currentResult == null) {
            Toast.makeText(this, "请先完成版本检查", Toast.LENGTH_SHORT).show()
            return
        }
        btnDownload.isEnabled = false
        tvStatus.text = "检查构建状态…"
        Thread {
            try {
                val latestBuiltSha = ApkDownloader.getLatestBuiltSha(currentBranch)
                runOnUiThread {
                    val cur = currentResult
                    if (cur != null && latestBuiltSha != null && latestBuiltSha != cur.sha) {
                        // 最新提交的构建还没完成，提示用户
                        btnDownload.isEnabled = true
                        tvStatus.text = "监测中（每 30 分钟）"
                        promptStaleDownload(cur.sha.take(8), latestBuiltSha.take(8))
                    } else {
                        // 一致（或查不到），直接下载
                        doDownload()
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    // 状态检查失败时容错，直接下载
                    btnDownload.isEnabled = true
                    tvStatus.text = "监测中（每 30 分钟）"
                    doDownload()
                }
            }
        }.start()
    }

    private fun promptStaleDownload(latestSha: String, builtSha: String) {
        AlertDialog.Builder(this)
            .setTitle("最新提交还在构建中")
            .setMessage("最新提交 $latestSha 的 APK 尚未构建完成。\n\n当前可下载的最新成功构建是 $builtSha（比最新少若干提交）。")
            .setPositiveButton("下载 $builtSha") { _, _ -> doDownload() }
            .setNegativeButton("取消", null)
            .show()
    }

    /** 启动下载保活前台服务（避免 App 切后台时被系统冻结而中断下载）。 */
    private fun startKeepAlive() {
        try {
            val intent = Intent(this, DownloadKeepAliveService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
        } catch (e: Exception) {
            android.util.Log.w("KsuCIMonitor", "startKeepAlive failed: ${e.message}")
        }
    }

    private fun stopKeepAlive() {
        try {
            stopService(Intent(this, DownloadKeepAliveService::class.java))
        } catch (_: Exception) {
        }
    }

    private fun doDownload() {
        btnDownload.isEnabled = false
        progress.visibility = View.VISIBLE
        progress.progress = 0
        startKeepAlive()
        val branch = currentBranch
        val artifactId = currentArtifact
        val artifact = ApkDownloader.artifactById(artifactId)
        Thread {
            try {
                val apk = ApkDownloader.downloadLatest(
                    branch = branch,
                    artifact = artifactId,
                    onProgress = { msg ->
                        runOnUiThread { tvStatus.text = msg }
                    },
                    onPercent = { pct ->
                        runOnUiThread {
                            progress.progress = pct
                            tvStatus.text = "下载中 $pct%"
                        }
                    }
                )
                val uri = saveToDownloads(apk.bytes, apk.fileName, artifact.isApk)
                stopKeepAlive()
                runOnUiThread {
                    progress.progress = 100
                    progress.visibility = View.GONE
                    tvStatus.text = "监测中（每 30 分钟）"
                    btnDownload.isEnabled = true
                    val verify = when (apk.verified) {
                        true -> "SHA256 校验通过"
                        else -> "未能校验 SHA256"
                    }
                    if (artifact.isApk) {
                        Toast.makeText(this, "已保存到 Download/KernelSU（$verify）", Toast.LENGTH_LONG).show()
                        promptInstall(uri)
                    } else {
                        Toast.makeText(this, "已保存 ${apk.fileName}（$verify）", Toast.LENGTH_LONG).show()
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("KsuCIMonitor", "download failed", e)
                stopKeepAlive()
                runOnUiThread {
                    progress.visibility = View.GONE
                    tvStatus.text = "监测中（每 30 分钟）"
                    btnDownload.isEnabled = true
                    Toast.makeText(this, "下载失败：${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun saveToDownloads(bytes: ByteArray, fileName: String, isApk: Boolean): Uri {
        val resolver = contentResolver
        val mime = if (isApk) "application/vnd.android.package-archive" else "application/octet-stream"
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, "Download/KernelSU")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw RuntimeException("无法创建下载文件")
        resolver.openOutputStream(uri).use { it!!.write(bytes) }
        val clear = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
        resolver.update(uri, clear, null, null)
        return uri
    }

    private fun promptInstall(uri: Uri) {
        try {
            val intent = Intent(Intent.ACTION_VIEW)
            intent.setDataAndType(uri, "application/vnd.android.package-archive")
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(this, "请在 Download/KernelSU 目录手动安装", Toast.LENGTH_LONG).show()
        }
    }

    private fun showHistoryDialog() {
        tvStatus.text = getString(R.string.history_loading)
        Thread {
            try {
                val list = ApkDownloader.ksuReleases()
                runOnUiThread {
                    tvStatus.text = "监测中（每 30 分钟）"
                    if (list.isEmpty()) {
                        Toast.makeText(this, R.string.history_empty, Toast.LENGTH_SHORT).show()
                        return@runOnUiThread
                    }
                    val labels = list.map { "${it.tag}  ·  ${it.date}" }.toTypedArray()
                    AlertDialog.Builder(this)
                        .setTitle(R.string.history_title)
                        .setItems(labels) { _, which -> downloadRelease(list[which]) }
                        .setNegativeButton("取消", null)
                        .show()
                }
            } catch (e: Exception) {
                android.util.Log.e("KsuCIMonitor", "history failed", e)
                val msg = friendlyError(e)
                runOnUiThread {
                    tvStatus.text = "监测中（每 30 分钟）"
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun downloadRelease(rel: ApkDownloader.KsuRelease) {
        btnDownload.isEnabled = false
        progress.visibility = View.VISIBLE
        progress.progress = 0
        startKeepAlive()
        Thread {
            try {
                val apk = ApkDownloader.downloadReleaseApk(
                    rel = rel,
                    mode = netMode,
                    onProgress = { msg -> runOnUiThread { tvStatus.text = msg } },
                    onPercent = { pct ->
                        runOnUiThread {
                            progress.progress = pct
                            tvStatus.text = "下载 ${rel.tag} $pct%"
                        }
                    }
                )
                val uri = saveToDownloads(apk.bytes, apk.fileName, true)
                stopKeepAlive()
                runOnUiThread {
                    progress.progress = 100
                    progress.visibility = View.GONE
                    tvStatus.text = "监测中（每 30 分钟）"
                    btnDownload.isEnabled = true
                    Toast.makeText(this, "已保存 ${apk.fileName}", Toast.LENGTH_LONG).show()
                    promptInstall(uri)
                }
            } catch (e: Exception) {
                android.util.Log.e("KsuCIMonitor", "release download failed", e)
                stopKeepAlive()
                runOnUiThread {
                    progress.visibility = View.GONE
                    tvStatus.text = "监测中（每 30 分钟）"
                    btnDownload.isEnabled = true
                    Toast.makeText(this, "下载失败：${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun display(r: KsuChecker.Result) {
        lastCommitUrl = r.commitUrl
        tvVersion.text = r.version
        tvVersionCode.text = r.versionCode?.toString() ?: "—"
        tvSha.text = r.shortSha
        tvDate.text = formatIso(r.date)
        tvMessage.text = r.message
        tvChanges.text = "查看更新内容（${currentCommits.size} 个提交）"
    }

    private fun tagOf(r: KsuChecker.Result): String = r.version.substringBefore('-')

    private fun showChangesDialog() {
        val commits = currentCommits
        if (commits.isEmpty()) {
            Toast.makeText(this, "暂无提交信息", Toast.LENGTH_SHORT).show()
            return
        }
        val sb = StringBuilder()
        commits.forEachIndexed { i, c ->
            sb.append("${i + 1}. ${c.title}\n    ${c.shortSha}")
            if (c.author.isNotEmpty()) sb.append(" · ${c.author}")
            sb.append("\n\n")
        }
        AlertDialog.Builder(this)
            .setTitle(currentChangesLabel)
            .setMessage(sb.toString().trim())
            .setPositiveButton("关闭", null)
            .show()
    }

    private fun formatTime(millis: Long): String {
        val f = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
        return f.format(Date(millis))
    }

    private fun formatIso(iso: String): String {
        return try {
            val inF = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
            inF.timeZone = TimeZone.getTimeZone("UTC")
            val d = inF.parse(iso)
            val outF = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
            outF.format(d!!)
        } catch (e: Exception) {
            iso
        }
    }
}
