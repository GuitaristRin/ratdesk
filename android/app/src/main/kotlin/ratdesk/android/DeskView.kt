package ratdesk.android

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import ratdesk.protocol.DesktopSession

/**
 * 远程画面视图：SurfaceView 渲染 + 平移/缩放 + 触屏手势 → 远端键鼠。
 *
 * 触屏映射（对齐 ToDesk/UU远程/RustDesk 的主流做法）：
 *   单指点/拖      = 左键点击 / 左键拖动
 *   单指长按       = 右键点击（震动反馈）
 *   双指捏合       = 缩放画面
 *   双指同向拖     = 画面铺满时=滚轮；放大后=平移画面
 *   三指点一下     = 中键点击
 * 坐标全部换算成"帧空间"再发给服务端。
 */
class DeskView(context: Context) : SurfaceView(context), SurfaceHolder.Callback {

    interface Sink {
        fun onMove(x: Int, y: Int)             // mm（帧空间）
        fun onButton(btn: Int, down: Boolean)   // md/mu
        fun onWheel(d: Int)                     // wh
    }

    var sink: Sink? = null
    var session: DesktopSession? = null

    /** 最新帧快照（SessionActivity 在 onFrame 里设置）。 */
    @Volatile private var snap: DesktopSession.Snapshot? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    // ---- 变换（view 像素 ←→ 帧像素） ----
    private var viewW = 0
    private var viewH = 0
    private var baseScale = 1f      // 适配屏幕的比例
    private var zoom = 1f           // 用户缩放倍数（1 = 铺满）
    private var panX = 0f
    private var panY = 0f
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var bitmap: Bitmap? = null
    private var bitmapW = 0
    private var bitmapH = 0
    private var dirty = true

    private var renderThread: Thread? = null
    @Volatile private var surfaceReady = false

    init {
        holder.addCallback(this)
    }

    fun setSnapshot(s: DesktopSession.Snapshot) {
        snap = s
        dirty = true
    }

    fun requestRender() {
        dirty = true
    }

    // ============================ 渲染 ============================

    override fun surfaceCreated(holder: SurfaceHolder) {
        surfaceReady = true
        renderThread = Thread {
            while (surfaceReady) {
                if (dirty) {
                    try {
                        drawOne(holder)
                    } catch (_: Exception) {
                    }
                    dirty = false
                }
                Thread.sleep(10)
            }
        }.also { it.start() }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        viewW = width
        viewH = height
        fitToScreen()
        dirty = true
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        surfaceReady = false
        renderThread?.join(500)
    }

    private fun fitToScreen() {
        val s = snap ?: return
        if (s.w <= 0 || s.h <= 0 || viewW <= 0 || viewH <= 0) return
        baseScale = minOf(viewW.toFloat() / s.w, viewH.toFloat() / s.h)
        if (zoom <= 1.0001f) centerContent()
    }

    private fun centerContent() {
        val s = snap ?: return
        val sc = baseScale * zoom
        panX = (viewW - s.w * sc) / 2f
        panY = (viewH - s.h * sc) / 2f
    }

    private fun drawOne(holder: SurfaceHolder) {
        val canvas = holder.lockCanvas() ?: return
        try {
            canvas.drawColor(Color.BLACK)
            val s = snap ?: return
            if (s.w <= 0 || s.h <= 0 || s.pixels.size < s.w * s.h) return
            if (bitmap == null || bitmapW != s.w || bitmapH != s.h) {
                bitmap = Bitmap.createBitmap(s.w, s.h, Bitmap.Config.ARGB_8888)
                bitmapW = s.w
                bitmapH = s.h
                fitToScreen()
            }
            bitmap!!.setPixels(s.pixels, 0, s.w, 0, 0, s.w, s.h)
            val m = Matrix()
            m.postScale(baseScale * zoom, baseScale * zoom)
            m.postTranslate(panX, panY)
            canvas.drawBitmap(bitmap!!, m, paint)
        } finally {
            try { holder.unlockCanvasAndPost(canvas) } catch (_: Exception) {}
        }
    }

    /** view 坐标 → 帧空间坐标（null = 点在画面外）。 */
    fun viewToFrame(vx: Float, vy: Float): IntArray? {
        val s = snap ?: return null
        val sc = baseScale * zoom
        val fx = ((vx - panX) / sc).toInt()
        val fy = ((vy - panY) / sc).toInt()
        if (fx < 0 || fy < 0 || fx >= s.w || fy >= s.h) return null
        return intArrayOf(fx, fy)
    }

    // ============================ 手势 ============================

    private val pointers = HashMap<Int, FloatArray>()     // id -> [x, y]
    private var leftDown = false
    private var dragging = false
    private var longFired = false
    private var downAt = 0L
    private var downX = 0f
    private var downY = 0f
    private val slop = 24f
    private var twoBaseDist = 0f
    private var twoBaseZoom = 1f
    private var twoLastCX = 0f
    private var twoLastCY = 0f
    private var scrollAccum = 0f
    private var threeDownAt = 0L
    private var middleFired = false

    private val longPress = Runnable {
        if (!dragging && pointers.size == 1 && !longFired) {
            longFired = true
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            viewToFrame(downX, downY)?.let { p ->
                sink?.onMove(p[0], p[1])
                sink?.onButton(2, true)      // 右键按下
                sink?.onButton(2, false)
            }
        }
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val idx = ev.actionIndex
                pointers[ev.getPointerId(idx)] = floatArrayOf(ev.getX(idx), ev.getY(idx))
                val n = pointers.size
                if (n == 1) {
                    dragging = false
                    longFired = false
                    downAt = System.currentTimeMillis()
                    downX = ev.x
                    downY = ev.y
                    mainHandler.postDelayed(longPress, 450)
                } else {
                    mainHandler.removeCallbacks(longPress)
                    if (leftDown) { sink?.onButton(1, false); leftDown = false }
                    if (n == 2) {
                        twoBaseDist = dist(ev, 0, 1)
                        twoBaseZoom = zoom
                        twoLastCX = centerX(ev)
                        twoLastCY = centerY(ev)
                        scrollAccum = 0f
                    }
                    if (n == 3 && !middleFired && System.currentTimeMillis() - threeDownAt > 400) {
                        middleFired = true
                        threeDownAt = System.currentTimeMillis()
                        performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
                        sink?.onButton(3, true)
                        sink?.onButton(3, false)
                    }
                }
            }

            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until ev.pointerCount) {
                    pointers[ev.getPointerId(i)] = floatArrayOf(ev.getX(i), ev.getY(i))
                }
                when (pointers.size) {
                    1 -> {
                        if (!dragging && dist2(downX, downY, ev.x, ev.y) > slop * slop) {
                            dragging = true
                            mainHandler.removeCallbacks(longPress)
                        }
                        if (dragging) {
                            viewToFrame(ev.x, ev.y)?.let { sink?.onMove(it[0], it[1]) }
                            if (!leftDown) { sink?.onButton(1, true); leftDown = true }
                        }
                    }
                    2 -> {
                        val d = dist(ev, 0, 1)
                        val cx = centerX(ev)
                        val cy = centerY(ev)
                        if (twoBaseDist > 10 && Math.abs(d - twoBaseDist) > 24) {
                            // 捏合缩放（围绕两指中心）
                            val midX = (twoLastCX + cx) / 2f
                            val oldScale = baseScale * zoom
                            zoom = (twoBaseZoom * (d / twoBaseDist)).coerceIn(1f, 8f)
                            val newScale = baseScale * zoom
                            panX = midX - (midX - panX) * (newScale / oldScale)
                            panY = midY(midX, cx, cy) - (midY(midX, cx, cy) - panY) * (newScale / oldScale)
                            clampPan()
                            dirty = true
                        } else {
                            val dx = cx - twoLastCX
                            val dy = cy - twoLastCY
                            if (zoom > 1.05f) {
                                // 放大状态：双指拖 = 平移画面
                                panX += dx
                                panY += dy
                                clampPan()
                                dirty = true
                            } else {
                                // 铺满状态：双指拖 = 滚轮
                                scrollAccum += dy
                                while (Math.abs(scrollAccum) > 60f) {
                                    val d2 = if (scrollAccum > 0) -1 else 1
                                    sink?.onWheel(d2)
                                    scrollAccum += if (scrollAccum > 0) -60f else 60f
                                }
                            }
                            twoLastCX = cx
                            twoLastCY = cy
                        }
                        twoLastCX = cx
                        twoLastCY = cy
                    }
                }
            }

            MotionEvent.ACTION_POINTER_UP -> {
                pointers.remove(ev.getPointerId(ev.actionIndex))
                if (pointers.isEmpty()) middleFired = false
            }

            MotionEvent.ACTION_UP -> {
                mainHandler.removeCallbacks(longPress)
                if (!longFired && !dragging && pointers.size == 1) {
                    // 单指轻点 = 左键
                    viewToFrame(ev.x, ev.y)?.let { p ->
                        sink?.onMove(p[0], p[1])
                        sink?.onButton(1, true)
                        sink?.onButton(1, false)
                    }
                }
                if (leftDown) { sink?.onButton(1, false); leftDown = false }
                if (pointers.size <= 1) middleFired = false
                pointers.clear()
                dragging = false
            }

            MotionEvent.ACTION_CANCEL -> {
                mainHandler.removeCallbacks(longPress)
                if (leftDown) { sink?.onButton(1, false); leftDown = false }
                pointers.clear()
            }
        }
        return true
    }

    private fun midY(x: Float, cx: Float, cy: Float): Float = cy

    private fun dist(ev: MotionEvent, a: Int, b: Int): Float {
        val dx = ev.getX(a) - ev.getX(b)
        val dy = ev.getY(a) - ev.getY(b)
        return Math.sqrt((dx * dx + dy * dy).toDouble()).toFloat()
    }

    private fun centerX(ev: MotionEvent): Float =
        if (ev.pointerCount >= 2) (ev.getX(0) + ev.getX(1)) / 2f else ev.x

    private fun centerY(ev: MotionEvent): Float =
        if (ev.pointerCount >= 2) (ev.getY(0) + ev.getY(1)) / 2f else ev.y

    private fun dist2(x1: Float, y1: Float, x2: Float, y2: Float): Float {
        val dx = x1 - x2
        val dy = y1 - y2
        return dx * dx + dy * dy
    }

    private fun clampPan() {
        val s = snap ?: return
        val sc = baseScale * zoom
        val w = s.w * sc
        val h = s.h * sc
        if (w <= viewW) panX = (viewW - w) / 2f else {
            panX = panX.coerceIn(viewW - w, 0f)
        }
        if (h <= viewH) panY = (viewH - h) / 2f else {
            panY = panY.coerceIn(viewH - h, 0f)
        }
    }
}
