package ratdesk.android

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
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
 * 两种触控模式（对齐 ToDesk / UU 远程）：
 *
 *  MODE_TOUCH 触控模式 —— 手指直接点画面
 *    单指点/拖      = 左键点击 / 左键拖动
 *    单指长按       = 右键点击（震动反馈）
 *    双指捏合       = 缩放画面
 *    双指同向拖     = 画面铺满时=滚轮；放大后=平移画面
 *    三指点一下     = 中键点击
 *
 *  MODE_MOUSE 鼠标模式 —— 手指控制屏幕上的虚拟光标，不直接碰画面
 *    单指拖动       = 移动光标（相对移动，带轻微加速；光标不会瞬移，操作小按钮更准）
 *    单指轻点       = 在光标处左键单击
 *    双指捏合/拖动  = 同触控模式（缩放 / 滚轮 / 平移）
 *    光标旁有放大镜  = 看清光标下的像素，落点一目了然
 *    左侧悬浮键      = 左键（双击锁定=拖拽）、右键、滚轮模式
 *
 * 坐标全部换算成"帧空间"再发给服务端。
 */
class DeskView(context: Context) : SurfaceView(context), SurfaceHolder.Callback {

    interface Sink {
        fun onMove(x: Int, y: Int)             // mm（帧空间）
        fun onButton(btn: Int, down: Boolean)   // md/mu
        fun onWheel(d: Int)                     // wh
    }

    enum class Mode { TOUCH, MOUSE }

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
    @Volatile private var dirty = true

    private var renderThread: Thread? = null
    @Volatile private var surfaceReady = false

    // ---- 触控模式 / 虚拟鼠标 ----
    var mode: Mode = Mode.MOUSE
        set(value) {
            field = value
            if (value == Mode.MOUSE) initCursor()
            hideMagnifier()
            invalidateOverlays()
            wakeRender()
        }

    /** 虚拟光标在"帧空间"的位置 */
    private var curFx = 0f
    private var curFy = 0f
    private var cursorInit = false
    private var showMagnifier = false
    private var magFx = 0f
    private var magFy = 0f

    /** 鼠标模式下的悬浮按键回调 */
    var onMouseButton: ((btn: Int, down: Boolean) -> Unit)? = null
    var onModeToggle: (() -> Unit)? = null

    init {
        holder.addCallback(this)
        setZOrderOnTop(false)
    }

    fun setSnapshot(s: DesktopSession.Snapshot, src: DesktopSession) {
        snap = s
        session = src          // 第一帧就带上会话引用，渲染时能用它的帧锁
        wakeRender()
    }

    fun requestRender() {
        wakeRender()
    }

    /** 切换到鼠标模式时，把光标放到画面中央 */
    private fun initCursor() {
        val s = snap ?: return
        if (!cursorInit) {
            curFx = s.w / 2f
            curFy = s.h / 2f
            cursorInit = true
        }
    }

    // ============================ 渲染 ============================

    private var lastDrawnGen = -1          // 上一帧画过的 gen：只画新帧，不空转
    private var lastRenderMs = 0.0

    override fun surfaceCreated(holder: SurfaceHolder) {
        surfaceReady = true
        renderThread = Thread {
            var running = true
            while (running && surfaceReady) {
                if (dirty) {
                    dirty = false
                    try {
                        drawOne(holder)
                    } catch (_: Exception) {
                    }
                } else {
                    // 没有新帧：用 wait/notify 挂起，而不是 10ms 轮询（省电、低延迟）
                    synchronized(renderLock) {
                        if (!dirty && surfaceReady) {
                            try {
                                (renderLock as Object).wait(200)
                            } catch (_: InterruptedException) {
                                running = false
                            }
                        }
                    }
                }
            }
        }.also { it.start() }
    }

    /** 有新内容要画：唤醒渲染线程。 */
    fun wakeRender() {
        dirty = true
        synchronized(renderLock) { (renderLock as Object).notifyAll() }
    }

    private val renderLock = Object()

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        viewW = width
        viewH = height
        fitToScreen()
        wakeRender()
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        surfaceReady = false
        wakeRender()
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

    private val cursorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 2f
    }
    private val cursorFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK; style = Paint.Style.FILL
    }
    private val magPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xE610151F.toInt(); style = Paint.Style.FILL
    }
    private val magBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF4E7CFF.toInt(); style = Paint.Style.STROKE; strokeWidth = 3f
    }
    private val magBitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    private fun drawOne(holder: SurfaceHolder) {
        val canvas = holder.lockCanvas() ?: return
        try {
            canvas.drawColor(Color.BLACK)
            val s = snap ?: return
            if (s.w <= 0 || s.h <= 0 || s.pixels.size < s.w * s.h) return
            val newFrame = s.gen != lastDrawnGen
            if (bitmap == null || bitmapW != s.w || bitmapH != s.h) {
                bitmap = Bitmap.createBitmap(s.w, s.h, Bitmap.Config.ARGB_8888)
                bitmapW = s.w
                bitmapH = s.h
                fitToScreen()
                if (mode == Mode.MOUSE) initCursor()
            }
            if (newFrame) {
                // 持 frameLock 拷贝：和 reader 的写入互斥，避免一帧里混进新旧两块内容
                session?.withFrameLock {
                    bitmap!!.setPixels(s.pixels, 0, s.w, 0, 0, s.w, s.h)
                } ?: bitmap!!.setPixels(s.pixels, 0, s.w, 0, 0, s.w, s.h)
                lastDrawnGen = s.gen
            }
            val m = Matrix()
            m.postScale(baseScale * zoom, baseScale * zoom)
            m.postTranslate(panX, panY)
            canvas.drawBitmap(bitmap!!, m, paint)

            // ---- 虚拟光标 + 放大镜（鼠标模式） ----
            if (mode == Mode.MOUSE && cursorInit) {
                val sc = baseScale * zoom
                val cx = panX + curFx * sc
                val cy = panY + curFy * sc
                drawCursor(canvas, cx, cy)
                if (showMagnifier) drawMagnifier(canvas, cx, cy)
            }
        } finally {
            try { holder.unlockCanvasAndPost(canvas) } catch (_: Exception) {}
        }
    }

    /** 画一个经典箭头光标（黑边白身，任何背景上都看得清）。 */
    private fun drawCursor(canvas: Canvas, x: Float, y: Float) {
        val p = Path()
        p.moveTo(x, y)
        p.lineTo(x, y + 34f)
        p.lineTo(x + 9f, y + 26f)
        p.lineTo(x + 15f, y + 38f)
        p.lineTo(x + 21f, y + 35f)
        p.lineTo(x + 15f, y + 23f)
        p.lineTo(x + 26f, y + 23f)
        p.close()
        canvas.drawPath(p, cursorFill)
        val outline = Paint(cursorPaint).apply { strokeWidth = 2.5f }
        canvas.drawPath(p, outline)
    }

    private val magSize = 200f
    private val magZoom = 2.5f
    private val magCross = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFF5252.toInt(); strokeWidth = 2f; strokeCap = Paint.Cap.ROUND
    }

    private fun drawMagnifier(canvas: Canvas, cx: Float, cy: Float) {
        val s = snap ?: return
        val bmp = bitmap ?: return
        // 放大镜放在光标右上方，不挡手；贴边时自动收进屏幕
        val left = (cx + 36f).coerceIn(0f, (viewW - magSize).coerceAtLeast(0f))
        val top = (cy - magSize - 36f).coerceIn(0f, (viewH - magSize).coerceAtLeast(0f))
        val dst = RectF(left, top, left + magSize, top + magSize)

        // 取样区：以光标所在帧坐标为中心，半径 = 放大镜半径 / 放大倍数（帧空间）
        val halfW = (magSize / magZoom / 2f).toInt().coerceAtLeast(1)
        val halfH = (magSize / magZoom / 2f).toInt().coerceAtLeast(1)
        val fcx = curFx.toInt().coerceIn(0, s.w - 1)
        val fcy = curFy.toInt().coerceIn(0, s.h - 1)
        val src = Rect(
            (fcx - halfW).coerceIn(0, (s.w - 2 * halfW).coerceAtLeast(0)),
            (fcy - halfH).coerceIn(0, (s.h - 2 * halfH).coerceAtLeast(0)),
            0, 0
        )
        src.right = (src.left + 2 * halfW).coerceAtMost(s.w)
        src.bottom = (src.top + 2 * halfH).coerceAtMost(s.h)

        canvas.drawOval(dst, magPaint)
        canvas.save()
        val clip = Path().apply { addOval(dst, Path.Direction.CW) }
        canvas.clipPath(clip)
        canvas.drawBitmap(bmp, src, dst, magBitmapPaint)
        canvas.restore()
        canvas.drawOval(dst, magBorder)

        // 十字准星：标出光标的精确落点
        val ccx = dst.centerX()
        val ccy = dst.centerY()
        canvas.drawLine(ccx - 16f, ccy, ccx - 5f, ccy, magCross)
        canvas.drawLine(ccx + 5f, ccy, ccx + 16f, ccy, magCross)
        canvas.drawLine(ccx, ccy - 16f, ccx, ccy - 5f, magCross)
        canvas.drawLine(ccx, ccy + 5f, ccx, ccy + 16f, magCross)
    }

    /** 通知外层（SessionActivity）刷新悬浮按键等叠层。 */
    private fun invalidateOverlays() {
        onModeToggle?.invoke()
    }

    // ============================ 坐标 ============================

    /** view 坐标 → 帧空间坐标（null = 点在画面外）。 */
    fun viewToFrame(vx: Float, vy: Float): IntArray? {
        val s = snap ?: return null
        val sc = baseScale * zoom
        val fx = ((vx - panX) / sc).toInt()
        val fy = ((vy - panY) / sc).toInt()
        return if (inFrame(fx, fy, s)) intArrayOf(fx, fy) else null
    }

    private fun inFrame(fx: Int, fy: Int, s: DesktopSession.Snapshot): Boolean =
        fx >= 0 && fy >= 0 && fx < s.w && fy < s.h

    /** 画面在屏幕上的矩形（给外层摆悬浮键时避让）。 */
    fun frameRectOnScreen(): RectF {
        val s = snap ?: return RectF()
        val sc = baseScale * zoom
        return RectF(panX, panY, panX + s.w * sc, panY + s.h * sc)
    }

    // ============================ 手势 ============================

    private val pointers = HashMap<Int, FloatArray>()     // id -> [x, y]
    private var leftDown = false
    private var dragging = false
    private var longFired = false
    private var downX = 0f
    private var downY = 0f
    private val slop = 18f
    private var twoBaseDist = 0f
    private var twoBaseZoom = 1f
    private var twoLastCX = 0f
    private var twoLastCY = 0f
    private var scrollAccum = 0f
    private var threeDownAt = 0L
    private var middleFired = false
    private var mouseMoved = false     // 鼠标模式：本次手势是否移动过光标
    private var curFxBefore = 0f       // 本次轻点前虚拟光标位置
    private var curFyBefore = 0f

    private val longPress = Runnable {
        if (mode == Mode.TOUCH && !dragging && pointers.size == 1 && !longFired) {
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
        val s0 = snap
        if (s0 != null) {
            log("touch action=0x${Integer.toHexString(ev.actionMasked)} mode=$mode ptrs=${ev.pointerCount} " +
                "xy=(${ev.x.toInt()},${ev.y.toInt()}) view=${viewW}x$viewH frame=${s0.w}x${s0.h} " +
                "scale=${baseScale * zoom} pan=(${panX.toInt()},${panY.toInt()}) " +
                "sink=${sink != null}")
        } else {
            log("touch action=0x${Integer.toHexString(ev.actionMasked)} but NO SNAPSHOT (no frame yet)")
        }
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val idx = ev.actionIndex
                pointers[ev.getPointerId(idx)] = floatArrayOf(ev.getX(idx), ev.getY(idx))
                val n = pointers.size
                if (n == 1) {
                    dragging = false
                    longFired = false
                    mouseMoved = false
                    downX = ev.x
                    downY = ev.y
                    lastX = ev.x
                    lastY = ev.y
                    if (mode == Mode.TOUCH) {
                        mainHandler.postDelayed(longPress, 450)
                        viewToFrame(downX, downY)?.let { p ->
                            log("down -> mm(${p[0]},${p[1]})")
                            sink?.onMove(p[0], p[1])
                        }
                    } else {
                        initCursor()
                        curFxBefore = curFx      // 记录点击前光标位置，供"点哪去哪"判定
                        curFyBefore = curFy
                        showMagnifier = true
                        wakeRender()
                    }
                } else {
                    mainHandler.removeCallbacks(longPress)
                    if (leftDown) { sink?.onButton(1, false); leftDown = false }
                    if (n >= 2) hideMagnifier()
                    if (n == 2) {
                        twoBaseDist = dist(ev, 0, 1)
                        twoBaseZoom = zoom
                        twoLastCX = centerX(ev)
                        twoLastCY = centerY(ev)
                        scrollAccum = 0f
                    }
                    if (n == 3 && !middleFired && System.currentTimeMillis() - threeDownAt > 400) {
                        threeDownAt = System.currentTimeMillis()
                        middleFired = true
                        performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
                        if (mode == Mode.TOUCH) {
                            sink?.onButton(3, true)
                            sink?.onButton(3, false)
                        }
                    }
                }
            }

            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until ev.pointerCount) {
                    pointers[ev.getPointerId(i)] = floatArrayOf(ev.getX(i), ev.getY(i))
                }
                when (pointers.size) {
                    1 -> if (mode == Mode.TOUCH) {
                        if (!dragging && dist2(downX, downY, ev.x, ev.y) > slop * slop) {
                            dragging = true
                            mainHandler.removeCallbacks(longPress)
                        }
                        if (dragging) {
                            viewToFrame(ev.x, ev.y)?.let { sink?.onMove(it[0], it[1]) }
                            if (!leftDown) {
                                log("drag start -> md(1) at (${ev.x.toInt()},${ev.y.toInt()})")
                                sink?.onButton(1, true); leftDown = true
                            }
                        }
                    } else {
                        // 鼠标模式：相对移动光标。手指移动多少，光标按比例移动；
                        // 帧被缩小显示时按 1/scale 放大位移，手感 = 光标跟手；
                        // 再加一点加速，让长距离移动更快到位。
                        val dx = ev.x - lastX
                        val dy = ev.y - lastY
                        moveCursorBy(dx, dy)
                        if (dist2(downX, downY, ev.x, ev.y) > slop * slop) mouseMoved = true
                    }
                    2 -> {
                        val d = dist(ev, 0, 1)
                        val cx = centerX(ev)
                        val cy = centerY(ev)
                        if (twoBaseDist > 10 && Math.abs(d - twoBaseDist) > 24) {
                            val midX = (twoLastCX + cx) / 2f
                            val oldScale = baseScale * zoom
                            zoom = (twoBaseZoom * (d / twoBaseDist)).coerceIn(1f, 8f)
                            val newScale = baseScale * zoom
                            panX = midX - (midX - panX) * (newScale / oldScale)
                            panY = midY(midX, cx, cy) - (midY(midX, cx, cy) - panY) * (newScale / oldScale)
                            clampPan()
                            wakeRender()
                        } else {
                            val dx = cx - twoLastCX
                            val dy = cy - twoLastCY
                            if (zoom > 1.05f) {
                                panX += dx
                                panY += dy
                                clampPan()
                                wakeRender()
                            } else {
                                scrollAccum += dy
                                while (Math.abs(scrollAccum) > 60f) {
                                    sink?.onWheel(if (scrollAccum > 0) -1 else 1)
                                    scrollAccum += if (scrollAccum > 0) -60f else 60f
                                }
                            }
                            twoLastCX = cx
                            twoLastCY = cy
                        }
                    }
                }
            }

            MotionEvent.ACTION_POINTER_UP -> {
                pointers.remove(ev.getPointerId(ev.actionIndex))
                if (pointers.isEmpty()) middleFired = false
            }

            MotionEvent.ACTION_UP -> {
                mainHandler.removeCallbacks(longPress)
                if (pointers.size == 1) {
                    if (mode == Mode.TOUCH) {
                        if (!longFired && !dragging) {
                            viewToFrame(ev.x, ev.y)?.let { p ->
                                log("tap -> mm(${p[0]},${p[1]}) + click(1)")
                                sink?.onMove(p[0], p[1])
                                sink?.onButton(1, true)
                                sink?.onButton(1, false)
                            }
                        }
                    } else if (!mouseMoved) {
                        // 鼠标模式轻点：两种直觉都满足 ——
                        //   · 点在光标附近 → 沿用光标位置单击（精调小按钮）
                        //   · 点得离光标较远 → 光标直接移到落点再单击（"点哪去哪"，最符合直觉）
                        val p = viewToFrame(ev.x, ev.y)
                        if (p == null) {
                            clickAtCursor()          // 点在画面外：点光标
                        } else {
                            val ddx = p[0] - curFxBefore
                            val ddy = p[1] - curFyBefore
                            val near = ddx * ddx + ddy * ddy <= NEAR_CURSOR * NEAR_CURSOR
                            cursorTo(p[0].toFloat(), p[1].toFloat())
                            log(if (near) "tap-near -> click (${p[0]},${p[1]})"
                                else "tap-far -> move+click (${p[0]},${p[1]})")
                            sink?.onMove(p[0], p[1])
                            sink?.onButton(1, true)
                            sink?.onButton(1, false)
                        }
                    }
                }
                if (leftDown) { sink?.onButton(1, false); leftDown = false }
                if (pointers.size <= 1) middleFired = false
                pointers.clear()
                dragging = false
                if (mode == Mode.MOUSE) hideMagnifier()
            }

            MotionEvent.ACTION_CANCEL -> {
                mainHandler.removeCallbacks(longPress)
                if (leftDown) { sink?.onButton(1, false); leftDown = false }
                pointers.clear()
                if (mode == Mode.MOUSE) hideMagnifier()
            }
        }
        lastX = ev.x
        lastY = ev.y
        return true
    }

    private var lastX = 0f
    private var lastY = 0f

    /** 鼠标模式：按手指位移移动虚拟光标（帧空间），并实时同步到远端。
     *
     *  增益 = 1/scale：手指在屏幕上挪 1px，光标在屏幕上也挪 1px（"跟手"）。
     *  帧被缩小时 1/scale > 1，帧空间的位移相应放大，但屏幕上的视觉位移不变。
     *  不加额外加速——加了会让光标一拖就冲出屏幕边界。
     */
    private fun moveCursorBy(dx: Float, dy: Float) {
        val s = snap ?: return
        initCursor()
        val gain = 1f / (baseScale * zoom).coerceAtLeast(0.01f)
        curFx = (curFx + dx * gain).coerceIn(0f, (s.w - 1).toFloat())
        curFy = (curFy + dy * gain).coerceIn(0f, (s.h - 1).toFloat())
        wakeRender()
        sink?.onMove(curFx.toInt().coerceIn(0, s.w - 1), curFy.toInt().coerceIn(0, s.h - 1))
    }

    /** 鼠标模式：把光标移到指定帧坐标并发送 mm + 单击。 */
    fun clickAtCursor() {
        val s = snap ?: return
        val fx = curFx.toInt().coerceIn(0, s.w - 1)
        val fy = curFy.toInt().coerceIn(0, s.h - 1)
        log("mouse-mode click at cursor -> mm($fx,$fy) + click(1)")
        sink?.onMove(fx, fy)
        sink?.onButton(1, true)
        sink?.onButton(1, false)
    }

    /** 鼠标模式：把光标移到指定帧坐标（不点击）。 */
    fun cursorTo(fx: Float, fy: Float) {
        val s = snap ?: return
        curFx = fx.coerceIn(0f, (s.w - 1).toFloat())
        curFy = fy.coerceIn(0f, (s.h - 1).toFloat())
        cursorInit = true
        wakeRender()
    }

    /** 发送一次 mm，把远端真实光标同步到虚拟光标位置。 */
    fun syncRemoteCursor() {
        val s = snap ?: return
        if (!cursorInit) return
        sink?.onMove(curFx.toInt().coerceIn(0, s.w - 1), curFy.toInt().coerceIn(0, s.h - 1))
    }

    /** 归位：取消缩放、画面居中铺满、光标回中央。 */
    fun zoomReset() {
        zoom = 1f
        centerContent()
        val s = snap ?: return
        curFx = s.w / 2f
        curFy = s.h / 2f
        cursorInit = true
        wakeRender()
    }

    private fun hideMagnifier() {
        if (showMagnifier) {
            showMagnifier = false
            wakeRender()
        }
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

    companion object {
        const val TAG = "RatDeskIn"
        private const val NEAR_CURSOR = 60f   // 帧空间：点得比这更近就沿用光标

        var debug = true                 // 输入链路诊断日志（真机排查用，量很小）
        private fun log(msg: String) {
            if (debug) android.util.Log.d(TAG, msg)
        }
    }
}
