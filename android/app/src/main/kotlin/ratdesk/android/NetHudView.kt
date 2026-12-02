package ratdesk.android

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View

/**
 * 右上角实时延迟与网络质量浮窗（极简紧凑胶囊）。
 *
 * - 按屏幕短边 dp 自适应缩放字号与边距，手机/平板都不占视野。
 * - 完全点击穿透（不拦截任何触控），绝不影响点击远端窗口右上角关闭按钮。
 * - 显示：4 格信号强度柱 + 分级着色 RTT(ms) + 网络质量/帧率。
 */
class NetHudView(context: Context) : View(context) {

    private val density = resources.displayMetrics.density
    private val shortDp: Float
        get() {
            val dm = resources.displayMetrics
            return minOf(dm.widthPixels, dm.heightPixels) / density
        }

    // 随屏幕短边自适应缩放（360dp 小屏 → 0.85x，420dp 常规手机 → 1.0x，平板 → 1.15x）
    private fun scale(): Float = (shortDp / 400f).coerceIn(0.82f, 1.18f)

    private var latText = "--"
    private var subText = ""
    private var bars = 0
    private var statusColor = 0xFF94A3B8.toInt()

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x9E0F1420.toInt()
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xAA475569.toInt()
        style = Paint.Style.STROKE
    }
    private val barOnPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val barOffPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF475569.toInt()
        style = Paint.Style.FILL
    }
    private val latPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFCBD5E1.toInt()
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
    }
    private val pillRect = RectF()
    private val barRect = RectF()

    init {
        isClickable = false
        isFocusable = false
    }

    /** 触控完全穿透到下层 DeskView。 */
    override fun onTouchEvent(event: MotionEvent): Boolean = false

    fun update(rttMs: Double?, jitterMs: Double, failCount: Int, fps: Int, paused: Boolean) {
        val (newBars, color, quality) = when {
            failCount >= 2 -> Triple(1, 0xFFEF4444.toInt(), "超时")
            rttMs == null -> Triple(0, 0xFF94A3B8.toInt(), "--")
            rttMs < 25.0 && jitterMs < 15.0 -> Triple(4, 0xFF22C55E.toInt(), "极佳")
            rttMs < 60.0 -> Triple(3, 0xFF84CC16.toInt(), "良好")
            rttMs < 120.0 -> Triple(2, 0xFFF59E0B.toInt(), "一般")
            else -> Triple(1, 0xFFEF4444.toInt(), "较差")
        }
        val newLat = when {
            failCount >= 2 -> "超时"
            rttMs != null -> "${rttMs.toInt().coerceAtLeast(1)}ms"
            else -> "--"
        }
        val newSub = when {
            paused -> " · 暂停"
            shortDp < 350f -> " · ${fps}fps"
            else -> " · $quality · ${fps}fps"
        }
        if (newLat == latText && newSub == subText && newBars == bars && color == statusColor) return
        val sizeChanged = newLat.length != latText.length || newSub.length != subText.length
        latText = newLat
        subText = newSub
        bars = newBars
        statusColor = color
        if (sizeChanged) requestLayout()
        invalidate()
    }

    private fun metrics(): FloatArray {
        val s = scale() * density
        val textPx = 10.5f * s
        val padX = 7.5f * s
        val padY = 3.5f * s
        val gap = 5f * s
        val bw = 2.2f * s
        val bgap = 1.6f * s
        val maxBh = 9.5f * s
        val barsW = 4f * bw + 3f * bgap
        return floatArrayOf(s, textPx, padX, padY, gap, bw, bgap, maxBh, barsW)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val m = metrics()
        val textPx = m[1]
        val padX = m[2]
        val padY = m[3]
        val gap = m[4]
        val barsW = m[8]
        latPaint.textSize = textPx
        subPaint.textSize = textPx
        val w1 = latPaint.measureText(latText)
        val w2 = if (subText.isEmpty()) 0f else subPaint.measureText(subText)
        val fm = latPaint.fontMetrics
        val textH = fm.descent - fm.ascent
        val w = (padX * 2f + barsW + gap + w1 + w2 + 2f).toInt()
        val h = (padY * 2f + maxOf(textH, m[7])).toInt()
        setMeasuredDimension(resolveSize(w, widthMeasureSpec), resolveSize(h, heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        val m = metrics()
        val s = m[0]
        val textPx = m[1]
        val padX = m[2]
        val gap = m[4]
        val bw = m[5]
        val bgap = m[6]
        val maxBh = m[7]
        val barsW = m[8]

        val stroke = maxOf(1f, 0.8f * s)
        borderPaint.strokeWidth = stroke
        pillRect.set(stroke / 2f, stroke / 2f, width - stroke / 2f, height - stroke / 2f)
        val rad = height / 2f
        canvas.drawRoundRect(pillRect, rad, rad, bgPaint)
        canvas.drawRoundRect(pillRect, rad, rad, borderPaint)

        // 4 格信号强度柱
        barOnPaint.color = statusColor
        val bot = (height + maxBh) / 2f
        var bx = padX
        val barRad = bw / 2f
        for (i in 0 until 4) {
            val bh = maxBh * (0.36f + 0.213f * i)
            barRect.set(bx, bot - bh, bx + bw, bot)
            canvas.drawRoundRect(barRect, barRad, barRad, if (i < bars) barOnPaint else barOffPaint)
            bx += bw + bgap
        }

        // 延迟数字（分级着色）+ 质量/帧率（浅灰）
        latPaint.textSize = textPx
        latPaint.color = statusColor
        subPaint.textSize = textPx
        val fm = latPaint.fontMetrics
        val baseline = (height - fm.ascent - fm.descent) / 2f
        val tx = padX + barsW + gap
        canvas.drawText(latText, tx, baseline, latPaint)
        if (subText.isNotEmpty()) {
            canvas.drawText(subText, tx + latPaint.measureText(latText), baseline, subPaint)
        }
    }
}
