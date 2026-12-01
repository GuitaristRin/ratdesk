package ratdesk.android

import android.annotation.SuppressLint
import android.graphics.Color
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import ratdesk.protocol.DesktopSession
import ratdesk.protocol.RatClient

/** 会话页：连接 → 远程画面 + 工具栏 + 快捷键面板。 */
class SessionActivity : AppCompatActivity(), DeskView.Sink {

    private var client: RatClient? = null
    private var ds: DesktopSession? = null
    private lateinit var deskView: DeskView
    private lateinit var statusText: TextView
    private lateinit var keysPanel: LinearLayout
    private lateinit var hiddenInput: EditText
    private val qualities = listOf("auto", "fluent", "hd", "eco")
    private val stickyMods = HashMap<String, Button>()   // Win/Ctrl/Alt/Shift
    private var backAt = 0L
    private var lastGen = 0
    private var framesAtT = 0L
    private var t0 = 0L

    // ---- 悬浮工具栏 / 鼠标模式按键 ----
    private lateinit var toolbar: LinearLayout
    private lateinit var mouseBar: LinearLayout
    private lateinit var leftBtn: Button
    private lateinit var wheelBtn: Button
    private var toolbarHideRun: Runnable? = null
    private var leftLocked = false          // 左键双击锁定（拖拽用）
    private var lastStatusAt = 0L             // 状态栏上次刷新时刻
    private var firstFrameAt = 0L             // 本会话第一帧到达时刻0=还没到）

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        // 边到边必须在 setContentView 之前设置：AppCompat 的内容视图在 setContentView
        // 时就按系统栏内边距布局，之后再改 decor 不生效（实测 ColorOS 仍留 115px 导航栏）
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            window.attributes.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }

        val host = intent.getStringExtra("host") ?: run { finish(); return }
        val port = intent.getIntExtra("port", 47777)
        val pw = intent.getStringExtra("password") ?: ""
        val quality = intent.getStringExtra("quality") ?: "auto"

        val pad = (10 * resources.displayMetrics.density).toInt()
        val root = FrameLayout(this)
        root.setBackgroundColor(Color.BLACK)

        // ---- 远程画面：始终占满整个窗口，工具栏/面板全部悬浮在它上面 ----
        deskView = DeskView(this)
        deskView.sink = this
        root.addView(deskView, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // ---- 顶部工具栏（悬浮，3 秒无操作自动隐藏；从屏幕顶部下滑唤出） ----
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(0xCC10151F.toInt())
            gravity = Gravity.CENTER_VERTICAL
            setPadding(pad, pad / 2, pad, pad / 2)
        }
        statusText = TextView(this).apply {
            text = "连接中…"; textSize = 12f; setTextColor(0xFFC6D0E0.toInt())
            maxLines = 1
        }
        bar.addView(statusText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val spinQuality = Spinner(this).apply {
            adapter = ArrayAdapter(this@SessionActivity,
                android.R.layout.simple_spinner_dropdown_item, qualities)
            setSelection(qualities.indexOf(quality).coerceAtLeast(0))
        }
        bar.addView(spinQuality)
        spinQuality.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: android.widget.AdapterView<*>?, v: View?, pos: Int, id: Long) {
                ds?.setQuality(qualities[pos])
            }
            override fun onNothingSelected(p: android.widget.AdapterView<*>?) {}
        }

        fun barBtn(s: String, onClick: (View) -> Unit) =
            Button(this).apply {
                text = s; textSize = 12f; setPadding(pad, 0, pad, 0); minWidth = 0
                minimumWidth = 0
                setBackgroundColor(0x00000000); setTextColor(0xFF9FB4FF.toInt())
                setOnClickListener(onClick)
            }
        val modeBtn = barBtn("模式:鼠标") { v ->
            val next = if (deskView.mode == DeskView.Mode.MOUSE) DeskView.Mode.TOUCH else DeskView.Mode.MOUSE
            deskView.mode = next
            (v as Button).text = if (next == DeskView.Mode.MOUSE) "模式:鼠标" else "模式:触控"
            mouseBar.visibility = if (next == DeskView.Mode.MOUSE) View.VISIBLE else View.GONE
            Toast.makeText(this, if (next == DeskView.Mode.MOUSE) "鼠标模式：拖动移动光标，轻点=左键" else "触控模式：手指直接点画面",
                Toast.LENGTH_SHORT).show()
            pokeToolbar()
        }
        bar.addView(modeBtn)
        bar.addView(barBtn("键盘") { toggleKeyboard(); pokeToolbar() })
        bar.addView(barBtn("按键") {
            keysPanel.visibility = if (keysPanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            if (keysPanel.visibility == View.VISIBLE) keysPanel.bringToFront()
            pokeToolbar()
        })
        bar.addView(barBtn("归位") { deskView.requestRender(); deskView.zoomReset(); pokeToolbar() })
        bar.addView(barBtn("断开") { disconnect() })
        root.addView(bar, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))
        toolbar = bar

        // ---- 鼠标模式悬浮键（屏幕右侧竖排，半透明） ----
        mouseBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0x6610151F.toInt())
            setPadding(pad / 2, pad / 2, pad / 2, pad / 2)
        }
        fun mouseKey(label: String, onClick: (View) -> Unit) = Button(this).apply {
            text = label; textSize = 12f; setPadding(pad / 2, 0, pad / 2, 0)
            minWidth = 0; minimumWidth = 0
            setBackgroundColor(0x991B2233.toInt()); setTextColor(0xFFE9EDF5.toInt())
            setOnClickListener(onClick)
        }
        leftBtn = mouseKey("左键") { onLeftKey() }
        leftBtn.setOnLongClickListener { onLeftKeyLong(); true }
        mouseBar.addView(leftBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(0, 0, 0, pad / 2)
        })
        mouseBar.addView(mouseKey("右键") {
            deskView.syncRemoteCursor()
            ds?.mouseDown(2); ds?.mouseUp(2)
            pokeToolbar()
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(0, 0, 0, pad / 2)
        })
        wheelBtn = mouseKey("滚轮↑") {
            deskView.syncRemoteCursor()
            repeat(3) { ds?.wheel(1) }          // 向上滚 3 格
            pokeToolbar()
        }
        mouseBar.addView(wheelBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(0, 0, 0, pad / 2)
        })
        mouseBar.addView(mouseKey("滚轮↓") {
            deskView.syncRemoteCursor()
            repeat(3) { ds?.wheel(-1) }         // 向下滚 3 格
            pokeToolbar()
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(mouseBar, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.END or Gravity.CENTER_VERTICAL).apply { setMargins(0, 0, pad, 0) })

        // ---- 快捷键面板（底部抽屉，悬浮半透明，默认收起） ----
        keysPanel = buildKeysPanel(pad)
        root.addView(keysPanel, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        keysPanel.visibility = View.GONE

        // ---- 隐藏输入框：承载软键盘 ----
        hiddenInput = EditText(this).apply {
            alpha = 0.03f; textSize = 1f
            inputType = InputType.TYPE_CLASS_TEXT
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    val txt = s?.toString() ?: return
                    for (ch in txt) {
                        if (ch == '\u0000') continue
                        Vk.fromChar(ch)?.let { vk ->
                            ds?.keyDown(vk)
                            ds?.keyUp(vk)
                        }
                    }
                    s.clear()
                }
            })
        }
        root.addView(hiddenInput, FrameLayout.LayoutParams(1, 1, Gravity.BOTTOM or Gravity.START))

        setContentView(root)
        applyImmersive()
        scheduleToolbarHide()

        // 连接参数存下来，断线重连要用
        connHost = host; connPort = port; connPw = pw; connQuality = quality

        // 连接状态覆盖层（断开/重连中/失败时盖在画面上）
        buildOverlay(root)
        startSession()
    }

    // ============================ 连接 / 断线重连 ============================

    private var connHost = ""
    private var connPort = 47777
    private var connPw = ""
    private var connQuality = "auto"
    private var reconnectAttempt = 0
    private var userQuit = false                 // 用户主动断开：不再重连
    private var connecting = false
    private lateinit var overlay: LinearLayout
    private lateinit var overlayTitle: TextView
    private lateinit var overlayMsg: TextView
    private lateinit var overlayRetry: Button

    /** 建立会话（首次连接和重连都走这里）。在后台线程调用。 */
    private fun startSession() {
        if (connecting || userQuit) return
        connecting = true
        Thread {
            try {
                val c = RatClient(connHost, connPort, connPw, "android-" + BuildConfig.VERSION_NAME)
                c.connect()
                // 告诉服务端"画面在屏幕上实际占多宽"：手机横屏 20:9 比显示器 16:10 更宽，
                // 画面是按高度适配的，所以用高度 × 显示器宽高比 折算。
                // 例：手机 2400x1080、显示器 2560x1600 → 画面 1728x1080 → 传 1728，
                // 服务端据此把帧缩到 1280x800（解码量降到 1/4，显示放大 1.35 倍几乎看不出）。
                val vw = (resources.displayMetrics.heightPixels * 16 / 10)
                    .coerceAtLeast(800)
                val session = DesktopSession(c, connQuality, false, object : DesktopSession.Listener {
                    override fun onFrame(s: DesktopSession) {
                        if (firstFrameAt == 0L) {
                            firstFrameAt = System.currentTimeMillis()
                            runOnUiThread { hideOverlay() }   // 第一帧到了：撤掉"等待画面"
                        }
                        // 像素直接交给渲染线程，不经过 UI 线程（30fps 下每秒 30 个 UI 任务没意义，
                        // 还会和读线程抢 frameLock）。状态栏文字 1 秒刷新一次就够。
                        deskView.setSnapshot(s.snapshot(), s)
                        val now = System.currentTimeMillis()
                        if (now - lastStatusAt > 1000) {
                            lastStatusAt = now
                            runOnUiThread { updateStatus() }
                        }
                    }

                    override fun onPaused(s: DesktopSession, reason: String, msg: String) {
                        // 被控端锁屏/断开/RDP 未显示时：抓不到屏，键鼠也注不进那个会话。
                        // 必须用覆盖层告诉用户，否则会以为"控制不了"是 App 坏了。
                        runOnUiThread {
                            statusText.text = "已暂停：$msg"
                            val why = when (reason) {
                                "locked" -> "被控端已锁屏（锁屏时无法截屏，也无法注入键鼠）"
                                "disconnected" -> "被控端的远程桌面会话已断开（RDP 未显示时会自动锁屏）"
                                else -> msg.ifEmpty { "被控端暂时无法提供画面" }
                            }
                            showOverlay("已暂停", why + "\n\n" +
                                    "被控端解锁 / 让 RDP 窗口可见后会自动恢复，不用重新连接。",
                                    retry = false)
                        }
                    }

                    override fun onResumed(s: DesktopSession) {
                        runOnUiThread {
                            statusText.text = "已恢复"
                            hideOverlay()
                        }
                    }

                    override fun onEnded(s: DesktopSession, msg: String) {
                        // 被控端主动结束（对方点了停止被控端 / 对方退出）——不重连
                        runOnUiThread {
                            showOverlay("会话已结束", msg, retry = true)
                        }
                    }

                    override fun onError(s: DesktopSession, err: String) {
                        // 网络断了：自动重连
                        runOnUiThread { onDisconnected(err) }
                    }
                }, viewW = vw)
                client = c
                ds = session
                runOnUiThread {
                    deskView.session = session
                    deskView.zoomReset()
                    statusText.text = "已连接 ${c.peerUser}@${c.peerHost}"
                    t0 = System.currentTimeMillis()
                    // 连上了但还没收到第一帧：显示"等待画面"，别让用户看着纯黑以为卡死
                    firstFrameAt = 0L
                    showOverlay("已连接", "正在等待被控端画面…", retry = false)
                    // 10 秒还没来画面：多半是被控端抓不到屏（RDP 窗口未显示 / 锁屏）
                    mainHandler.postDelayed({
                        if (firstFrameAt == 0L && !isFinishing) {
                            showOverlay("已连接，但没有画面",
                                "被控端抓不到屏幕。\n常见原因：\n" +
                                "· 被控端是 RDP 会话且窗口未显示（最小化/被遮挡）\n" +
                                "· 被控端已锁屏\n" +
                                "· 被控端没有连接显示器\n\n" +
                                "在被控端解锁 / 让 RDP 窗口可见后会自动出现画面。",
                                retry = false)
                        }
                    }, 10_000)
                    if (reconnectAttempt > 0) Toast.makeText(this, "已重新连接", Toast.LENGTH_SHORT).show()
                    reconnectAttempt = 0
                    hideOverlay()
                }
            } catch (e: Exception) {
                val msg = e.message ?: e.javaClass.simpleName
                runOnUiThread {
                    if (reconnectAttempt == 0) {
                        // 首次连接就失败：不自动重试（多半是密码错/IP 错），给重试按钮
                        showOverlay("连接失败", msg, retry = true)
                    } else {
                        scheduleReconnect(msg)
                    }
                }
            } finally {
                connecting = false
            }
        }.start()
    }

    /** 断线了：清掉旧会话，安排重连。 */
    private fun onDisconnected(reason: String) {
        if (userQuit) return
        try { ds?.close() } catch (_: Exception) {}
        try { client?.close() } catch (_: Exception) {}
        ds = null
        client = null
        scheduleReconnect(reason)
    }

    private fun scheduleReconnect(reason: String) {
        if (userQuit || reconnectAttempt >= 6) {
            showOverlay("连接已断开", reason + "\n自动重连失败，请检查网络后重试。", retry = true)
            return
        }
        reconnectAttempt++
        val delay = (600L * reconnectAttempt).coerceAtMost(4000L)    // 0.6s, 1.2s, ... 最长 4s
        showOverlay("连接已断开", "正在重连（第 $reconnectAttempt 次）…\n$reason", retry = false)
        mainHandler.postDelayed({ if (!userQuit && !isFinishing) startSession() }, delay)
    }

    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    private fun buildOverlay(root: FrameLayout) {
        val pad = (20 * resources.displayMetrics.density).toInt()
        overlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xE60F1420.toInt())
            gravity = Gravity.CENTER
            setPadding(pad, pad, pad, pad)
            visibility = View.GONE
        }
        overlayTitle = TextView(this).apply {
            textSize = 18f; setTextColor(0xFFE9EDF5.toInt()); gravity = Gravity.CENTER
        }
        overlayMsg = TextView(this).apply {
            textSize = 13f; setTextColor(0xFF9FB4FF.toInt()); gravity = Gravity.CENTER
            setPadding(0, pad / 2, 0, pad)
        }
        overlayRetry = Button(this).apply {
            text = "重试"; textSize = 14f
            setBackgroundColor(0xFF4E7CFF.toInt()); setTextColor(0xFFFFFFFF.toInt())
            setOnClickListener {
                reconnectAttempt = 0
                hideOverlay()
                startSession()
            }
        }
        overlay.addView(overlayTitle)
        overlay.addView(overlayMsg)
        overlay.addView(overlayRetry)
        root.addView(overlay, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun showOverlay(title: String, msg: String, retry: Boolean) {
        if (!::overlay.isInitialized) return
        overlayTitle.text = title
        overlayMsg.text = msg
        overlayRetry.visibility = if (retry) View.VISIBLE else View.GONE
        overlay.visibility = View.VISIBLE
        overlay.bringToFront()
    }

    private fun hideOverlay() {
        if (!::overlay.isInitialized) return
        overlay.visibility = View.GONE
    }

    // ============================ 生命周期 ============================

    private var bgAt = 0L

    override fun onResume() {
        super.onResume()
        applyImmersive()
        // 切后台超过 20 秒：连接大概率已被系统杀掉，主动重建，比等超时快
        if (bgAt > 0 && System.currentTimeMillis() - bgAt > 20_000 && !userQuit && connecting == false && ds != null) {
            onDisconnected("从后台恢复")
        }
        bgAt = 0
    }

    override fun onPause() {
        super.onPause()
        bgAt = System.currentTimeMillis()
    }

    // ============================ DeskView.Sink ============================

    override fun onMove(x: Int, y: Int) {
        ds?.mouseMove(x, y)
    }

    override fun onButton(btn: Int, down: Boolean) {
        if (down) ds?.mouseDown(btn) else ds?.mouseUp(btn)
    }

    override fun onWheel(d: Int) {
        ds?.wheel(d)
    }

    // ============================ 快捷键面板 ============================

    @SuppressLint("SetTextI18n")
    private fun buildKeysPanel(pad: Int): LinearLayout {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xE610151F.toInt())
            setPadding(pad, pad, pad, pad)
        }

        fun keyBtn(label: String, vk: Int): Button =
            Button(this).apply {
                text = label; textSize = 12f
                isAllCaps = false
                minWidth = 0; minimumWidth = 0
                setPadding(pad, 0, pad, 0)
                setBackgroundColor(0xFF1B2233.toInt()); setTextColor(0xFFE9EDF5.toInt())
                setOnClickListener {
                    ds?.keyDown(vk)
                    ds?.keyUp(vk)
                }
            }

        // 第一排：粘滞修饰键（点击保持按下/抬起）
        val rowMods = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for ((label, vk) in listOf("Win" to 0x5B, "Ctrl" to 0x11, "Alt" to 0x12, "Shift" to 0x10)) {
            val b = Button(this).apply {
                text = label; textSize = 12f; isAllCaps = false; minWidth = 0; minimumWidth = 0
                setPadding(pad / 2, 0, pad / 2, 0)
                setBackgroundColor(0xFF1B2233.toInt()); setTextColor(0xFFE9EDF5.toInt())
                setOnClickListener {
                    val on = tag == true
                    if (on) {
                        tag = false
                        setBackgroundColor(0xFF1B2233.toInt())
                        ds?.keyUp(vk)
                    } else {
                        tag = true
                        setBackgroundColor(0xFF4E7CFF.toInt())
                        ds?.keyDown(vk)
                    }
                }
            }
            stickyMods[label] = b
            rowMods.addView(b, LinearLayout.LayoutParams(0, dp(44), 1f).apply { setMargins(2, 2, 2, 2) })
        }
        panel.addView(rowMods)
        releaseSticky()

        // 常用键
        val rowCommon = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for ((label, vk) in listOf(
            "Esc" to 0x1B, "Tab" to 0x09, "Enter" to 0x0D, "←—" to 0x08,
            "Del" to 0x2E, "Home" to 0x24, "End" to 0x23, "PgU" to 0x21, "PgD" to 0x22,
        )) {
            rowCommon.addView(keyBtn(label, vk), LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        panel.addView(rowCommon)

        // 方向键
        val rowArrows = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        for ((label, vk) in listOf("↑" to 0x26, "←" to 0x25, "↓" to 0x28, "→" to 0x27)) {
            rowArrows.addView(keyBtn(label, vk), LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        panel.addView(rowArrows)

        // F1-F12（横向滚动）
        val scroll = HorizontalScrollView(this)
        val rowF = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (i in 1..12) {
            rowF.addView(keyBtn("F$i", 0x6F + i), LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)).apply { setMargins(2, 2, 2, 2) })
        }
        scroll.addView(rowF)
        panel.addView(scroll)

        // 组合键
        val rowCombo = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun combo(label: String, vararg vks: Int) {
            rowCombo.addView(Button(this).apply {
                text = label; textSize = 12f; isAllCaps = false; minWidth = 0; minimumWidth = 0
                setPadding(pad / 2, 0, pad / 2, 0)
                setBackgroundColor(0xFF1B2233.toInt()); setTextColor(0xFFE9EDF5.toInt())
                setOnClickListener {
                    for (vk in vks) ds?.keyDown(vk)
                    for (vk in vks.reversed()) ds?.keyUp(vk)
                }
            }, LinearLayout.LayoutParams(0, dp(44), 1f).apply { setMargins(2, 2, 2, 2) })
        }
        combo("Ctrl+C", 0x11, 0x43)
        combo("Ctrl+V", 0x11, 0x56)
        combo("Ctrl+S", 0x11, 0x53)
        combo("Ctrl+Z", 0x11, 0x5A)
        combo("Ctrl+A", 0x11, 0x41)
        combo("Alt+F4", 0x12, 0x73)
        panel.addView(rowCombo)

        // 释放修饰键
        val rowRel = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        rowRel.addView(Button(this).apply {
            text = "释放全部按键"; textSize = 12f; isAllCaps = false; minWidth = 0; minimumWidth = 0
            setBackgroundColor(0xFF2A1B22.toInt()); setTextColor(0xFFFFB4C0.toInt())
            setOnClickListener { releaseSticky(); ds?.releaseAll() }
        }, LinearLayout.LayoutParams(0, dp(44), 1f).apply { setMargins(2, 2, 2, 2) })
        panel.addView(rowRel)

        return panel
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun releaseSticky() {
        for (b in stickyMods.values) {
            b.tag = false
            b.setBackgroundColor(0xFF1B2233.toInt())
        }
    }

    // ============================ 沉浸式 / 悬浮工具栏 ============================

    /** 全面屏沉浸：隐藏状态栏、导航栏、刘海，画面铺满整个屏幕。 */
    @SuppressLint("InlinedApi")
    private fun applyImmersive() {
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
        @Suppress("DEPRECATION")
        window.setStatusBarColor(Color.TRANSPARENT)
        @Suppress("DEPRECATION")
        window.setNavigationBarColor(Color.TRANSPARENT)
        // 真正铺满：旧版 FLAG 在部分 ROM 上内容仍会被导航栏挤进来
        // （实测 ColorOS：窗口只有 2285/2400 宽，画面偏一侧、触控区少 115px）。
        // setDecorFitsSystemWindows(false) 让内容延伸到系统栏下；刘海区也用起来。
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            window.attributes.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyImmersive()
    }

    /** 用户有操作 → 工具栏显示并续命 3 秒。 */
    private fun pokeToolbar() {
        toolbar.visibility = View.VISIBLE
        scheduleToolbarHide()
    }

    private fun scheduleToolbarHide() {
        toolbarHideRun?.let { toolbar.removeCallbacks(it) }
        val r = Runnable { if (keysPanel.visibility != View.VISIBLE) toolbar.visibility = View.GONE }
        toolbarHideRun = r
        toolbar.postDelayed(r, 3000)
    }

    /** 从屏幕顶部下滑 / 点顶部边缘 → 唤出工具栏。 */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN && ev.y < 48 * resources.displayMetrics.density) {
            pokeToolbar()
        } else if (ev.actionMasked == MotionEvent.ACTION_MOVE && ev.y < 24 * resources.displayMetrics.density) {
            pokeToolbar()
        }
        return super.dispatchTouchEvent(ev)
    }

    // ============================ 鼠标模式悬浮键 ============================

    /** 左键键：单击=按下并抬起；双击=锁定（再点解锁），锁定期间拖动光标 = 左键拖拽。 */
    private fun onLeftKey() {
        deskView.syncRemoteCursor()
        if (leftLocked) {
            ds?.mouseUp(1)
            leftLocked = false
            leftBtn.text = "左键"
            leftBtn.setBackgroundColor(0x991B2233.toInt())
            Toast.makeText(this, "已解锁左键", Toast.LENGTH_SHORT).show()
        } else {
            ds?.mouseDown(1)
            ds?.mouseUp(1)
        }
        pokeToolbar()
    }

    /** 左键键长按 = 锁定（用于拖拽文件/窗口）。 */
    fun onLeftKeyLong() {
        if (leftLocked) return
        deskView.syncRemoteCursor()
        leftLocked = true
        ds?.mouseDown(1)
        leftBtn.text = "拖拽中"
        leftBtn.setBackgroundColor(0xFF4E7CFF.toInt())
        Toast.makeText(this, "左键已锁定，拖动光标即可拖拽；再点左键键解锁", Toast.LENGTH_SHORT).show()
    }

    // ============================ 键盘 / 状态栏 ============================

    private fun toggleKeyboard() {
        if (hiddenInput.visibility == View.VISIBLE) {
            val imm = getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
            imm.hideSoftInputFromWindow(hiddenInput.windowToken, 0)
            hiddenInput.clearFocus()
        } else {
            hiddenInput.visibility = View.VISIBLE
            hiddenInput.requestFocus()
            val imm = getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
            imm.showSoftInput(hiddenInput, 0)
        }
    }

    /** 物理键盘（蓝牙键盘）：直接映射 VK。 */
    override fun dispatchKeyEvent(ev: KeyEvent): Boolean {
        val vk = Vk.fromKeyCode(ev.keyCode)
        if (vk != null && ds != null) {
            if (ev.action == KeyEvent.ACTION_DOWN) ds?.keyDown(vk)
            else if (ev.action == KeyEvent.ACTION_UP) ds?.keyUp(vk)
            if (ev.keyCode != KeyEvent.KEYCODE_BACK) return true
        }
        return super.dispatchKeyEvent(ev)
    }

    private fun updateStatus() {
        val s = ds ?: return
        val now = System.currentTimeMillis()
        if (now - t0 >= 1000) {
            val dt = (now - t0) / 1000.0
            val fps = (s.frames - framesAtT) / dt
            framesAtT = s.frames
            t0 = now
            statusText.text = "${s.w * s.scale}x${s.h * s.scale}  %.1f帧/s  %s".format(
                fps, if (s.paused != null) "已暂停" else "")
        }
    }

    private fun disconnect() {
        userQuit = true
        mainHandler.removeCallbacksAndMessages(null)
        try { ds?.close() } catch (_: Exception) {}
        try { client?.close() } catch (_: Exception) {}
        finish()
    }

    override fun onBackPressed() {
        if (System.currentTimeMillis() - backAt > 2000) {
            backAt = System.currentTimeMillis()
            Toast.makeText(this, "再按一次返回键断开", Toast.LENGTH_SHORT).show()
        } else {
            disconnect()
        }
    }

    override fun onDestroy() {
        try { ds?.close() } catch (_: Exception) {}
        try { client?.close() } catch (_: Exception) {}
        super.onDestroy()
    }
}
