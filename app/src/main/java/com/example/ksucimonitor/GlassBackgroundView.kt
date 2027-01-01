package com.example.ksucimonitor

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.Build
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat

/**
 * 毛玻璃背景：用主题动态色画柔和的光斑渐变，API 31+ 叠加 RenderEffect 模糊，
 * 让上层半透明卡片呈现磨砂质感。
 */
class GlassBackgroundView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val cPrimary = resolveColor(com.google.android.material.R.attr.colorPrimary)
    private val cSecondary = resolveColor(com.google.android.material.R.attr.colorSecondary)
    private val cTertiary = resolveColor(com.google.android.material.R.attr.colorTertiary)
    private val cSurface = resolveColor(com.google.android.material.R.attr.colorSurface)

    private fun resolveColor(attrRes: Int): Int {
        val tv = android.util.TypedValue()
        context.theme.resolveAttribute(attrRes, tv, true)
        return tv.data
    }

    init {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            setRenderEffect(
                android.graphics.RenderEffect.createBlurEffect(60f, 60f, Shader.TileMode.CLAMP)
            )
        }
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // 底色
        paint.shader = LinearGradient(
            0f, 0f, w, h,
            intArrayOf(cSurface, blend(cSurface, cPrimary, 0.12f)),
            null, Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, paint)

        // 光斑 1：左上主色
        paint.shader = RadialGradient(
            w * 0.18f, h * 0.12f, w * 0.75f,
            intArrayOf(withAlpha(cPrimary, 0.55f), Color.TRANSPARENT),
            null, Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, paint)

        // 光斑 2：右上第三色
        paint.shader = RadialGradient(
            w * 0.88f, h * 0.22f, w * 0.6f,
            intArrayOf(withAlpha(cTertiary, 0.45f), Color.TRANSPARENT),
            null, Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, paint)

        // 光斑 3：底部第二色
        paint.shader = RadialGradient(
            w * 0.5f, h * 0.95f, w * 0.8f,
            intArrayOf(withAlpha(cSecondary, 0.4f), Color.TRANSPARENT),
            null, Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, paint)

        paint.shader = null
    }

    private fun withAlpha(color: Int, alpha: Float): Int {
        val a = (Color.alpha(color) * alpha).toInt().coerceIn(0, 255)
        return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color))
    }

    private fun blend(a: Int, b: Int, t: Float): Int {
        val r = (Color.red(a) * (1 - t) + Color.red(b) * t).toInt()
        val g = (Color.green(a) * (1 - t) + Color.green(b) * t).toInt()
        val bl = (Color.blue(a) * (1 - t) + Color.blue(b) * t).toInt()
        return Color.rgb(r, g, bl)
    }
}
