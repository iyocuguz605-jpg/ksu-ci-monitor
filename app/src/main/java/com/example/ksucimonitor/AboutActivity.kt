package com.example.ksucimonitor

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.updatePadding

class AboutActivity : AppCompatActivity() {

    private lateinit var tvVersion: TextView
    private lateinit var tvUpdateStatus: TextView
    private lateinit var btnCheckUpdate: Button
    private lateinit var llChangelog: LinearLayout
    private lateinit var tvChangelogState: TextView

    private val cards by lazy {
        listOf(
            findViewById<View>(R.id.card_app),
            findViewById<View>(R.id.card_update),
            findViewById<View>(R.id.card_repo),
            findViewById<View>(R.id.card_changelog)
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_about)

        // 沉浸全屏：内容延伸到状态栏/导航栏，由 insets 控制安全区
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        // 状态栏图标用深色（浅色背景）
        val ic = WindowInsetsControllerCompat(window, window.decorView)
        ic.isAppearanceLightStatusBars = true
        ic.isAppearanceLightNavigationBars = true

        tvVersion = findViewById(R.id.tv_app_version)
        tvUpdateStatus = findViewById(R.id.tv_update_status)
        btnCheckUpdate = findViewById(R.id.btn_check_update)
        llChangelog = findViewById(R.id.ll_changelog)
        tvChangelogState = findViewById(R.id.tv_changelog_state)

        val versionName = packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
        val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            packageManager.getPackageInfo(packageName, 0).longVersionCode
        } else {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(packageName, 0).versionCode.toLong()
        }
        tvVersion.text = "v$versionName ($versionCode)"

        applyInsets()

        findViewById<View>(R.id.card_repo).setOnClickListener {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(UpdateChecker.REPO_URL)))
        }

        setupTokenCard()

        btnCheckUpdate.setOnClickListener { checkUpdate(versionName) }

        // 进场动效：卡片依次上浮淡入（时间基准，120Hz 上同样顺滑）
        playEnterAnimation()

        loadChangelog()
    }

    private fun setupTokenCard() {
        val tv = findViewById<TextView>(R.id.tv_token_state)
        val card = findViewById<View>(R.id.card_token)
        fun refresh() {
            val t = GhClient.token
            tv.text = getString(
                if (t.isNullOrBlank()) R.string.about_token_unset else R.string.about_token_set
            )
        }
        refresh()
        card.setOnClickListener {
            val input = EditText(this).apply {
                hint = "ghp_…"
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                setText(GhClient.token ?: "")
            }
            val pad = (20 * resources.displayMetrics.density).toInt()
            input.setPadding(pad, pad / 2, pad, pad / 2)
            AlertDialog.Builder(this)
                .setTitle(R.string.about_token_title)
                .setMessage(R.string.about_token_hint)
                .setView(input)
                .setPositiveButton("保存") { _, _ ->
                    val t = input.text.toString().trim()
                    val prefs = getSharedPreferences("ksu_ci", MODE_PRIVATE)
                    prefs.edit().putString("gh_token", t).apply()
                    GhClient.token = t.ifBlank { null }
                    refresh()
                    Toast.makeText(
                        this,
                        if (t.isBlank()) "已清除 Token（恢复 60 次/小时）" else "已保存，限额提升到 5000 次/小时",
                        Toast.LENGTH_SHORT
                    ).show()
                }
                .setNeutralButton("清除") { _, _ ->
                    val prefs = getSharedPreferences("ksu_ci", MODE_PRIVATE)
                    prefs.edit().remove("gh_token").apply()
                    GhClient.token = null
                    refresh()
                }
                .setNegativeButton("取消", null)
                .show()
        }
    }

    /** 挖孔安全区 + 系统栏 insets。 */
    private fun applyInsets() {        val root = findViewById<View>(R.id.about_root)
        val content = findViewById<View>(R.id.about_content)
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

    /** 120Hz 友好的进场动效：基于时间的曲线，不依赖帧率。 */
    private fun playEnterAnimation() {
        val interpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
        cards.forEachIndexed { index, view ->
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

    private fun checkUpdate(versionName: String) {
        btnCheckUpdate.isEnabled = false
        tvUpdateStatus.text = getString(R.string.about_update_checking)
        Thread {
            try {
                val info = UpdateChecker.checkLatest(versionName)
                runOnUiThread {
                    btnCheckUpdate.isEnabled = true
                    if (info.hasUpdate) {
                        tvUpdateStatus.text = getString(
                            R.string.about_update_available, info.latest.tag
                        )
                        Toast.makeText(
                            this,
                            "发现新版本 ${info.latest.tag}",
                            Toast.LENGTH_SHORT
                        ).show()
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(info.latest.htmlUrl)))
                    } else {
                        tvUpdateStatus.text = getString(
                            R.string.about_update_latest, versionName
                        )
                    }
                    // 同步刷新更新日志
                    loadChangelog()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    btnCheckUpdate.isEnabled = true
                    tvUpdateStatus.text = getString(R.string.about_update_failed, e.message)
                }
            }
        }.start()
    }

    private fun loadChangelog() {
        tvChangelogState.visibility = View.VISIBLE
        tvChangelogState.text = getString(R.string.about_changelog_loading)
        Thread {
            try {
                val releases = UpdateChecker.releases()
                runOnUiThread {
                    llChangelog.removeAllViews()
                    if (releases.isEmpty()) {
                        tvChangelogState.text = getString(R.string.about_changelog_empty)
                        return@runOnUiThread
                    }
                    tvChangelogState.visibility = View.GONE
                    releases.forEach { rel -> llChangelog.addView(buildReleaseView(rel)) }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    tvChangelogState.text = getString(R.string.about_changelog_failed, e.message)
                }
            }
        }.start()
    }

    private fun themeColor(attr: Int): Int {
        val tv = android.util.TypedValue()
        theme.resolveAttribute(attr, tv, true)
        return if (tv.resourceId != 0) {
            androidx.core.content.ContextCompat.getColor(this, tv.resourceId)
        } else {
            tv.data
        }
    }

    private fun buildReleaseView(rel: UpdateChecker.Release): View {
        val density = resources.displayMetrics.density
        val colorPrimary = themeColor(android.R.attr.textColorPrimary)
        val colorSecondary = themeColor(android.R.attr.textColorSecondary)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, (10 * density).toInt(), 0, (10 * density).toInt())
        }

        val title = TextView(this).apply {
            text = "${rel.tag}  ${if (rel.name.isNotEmpty() && rel.name != rel.tag) rel.name else ""}".trim()
            setTextColor(colorPrimary)
            textSize = 14f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        container.addView(title)

        val date = TextView(this).apply {
            text = rel.publishedAt.take(10)
            setTextColor(colorSecondary)
            textSize = 11f
            setPadding(0, (2 * density).toInt(), 0, 0)
        }
        container.addView(date)

        val body = TextView(this).apply {
            val short = rel.body.lineSequence()
                .filter { it.isNotBlank() && !it.startsWith("#") && !it.startsWith("```") }
                .take(4)
                .joinToString("\n")
                .replace("**", "")
                .replace("`", "")
                .take(220)
            text = short
            setTextColor(colorPrimary)
            textSize = 12f
            setPadding(0, (4 * density).toInt(), 0, 0)
        }
        container.addView(body)

        // 同心圆角：卡片 28dp 圆角 + 16dp 内边距 → 内部行圆角 12dp
        container.setOnClickListener {
            runCatching {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(rel.htmlUrl)))
            }
        }
        return container
    }
}
