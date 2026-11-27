package ratdesk.android

import android.annotation.SuppressLint
import android.graphics.Color
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)

        val host = intent.getStringExtra("host") ?: run { finish(); return }
        val port = intent.getIntExtra("port", 47777)
        val pw = intent.getStringExtra("password") ?: ""
        val quality = intent.getStringExtra("quality") ?: "auto"

        val pad = (10 * resources.displayMetrics.density).toInt()
        val root = FrameLayout(this)
        root.setBackgroundColor(Color.BLACK)

        // ---- 远程画面 ----
        deskView = DeskView(this)
        deskView.sink = this
        root.addView(deskView, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // ---- 顶部工具栏 ----
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(0xCC10151F.toInt())
            gravity = Gravity.CENTER_VERTICAL
            setPadding(pad, pad / 2, pad, pad / 2)
        }
        statusText = TextView(this).apply {
            text = "连接中…"; textSize = 12f; setTextColor(0xFFC6D0E0.toInt())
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

        val ds0 = ds
        fun barBtn(s: String, onClick: (View) -> Unit) =
            Button(this).apply {
                text = s; textSize = 12f; setPadding(pad, 0, pad, 0)
                setBackgroundColor(0x00000000); setTextColor(0xFF9FB4FF.toInt())
                setOnClickListener(onClick)
            }
        bar.addView(barBtn("键盘") { toggleKeyboard() })
        bar.addView(barBtn("按键") { keysPanel.visibility = if (keysPanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE })
        bar.addView(barBtn("断开") { disconnect() })

        root.addView(bar, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))

        // ---- 快捷键面板（底部抽屉） ----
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

        // 后台连接
        Thread {
            try {
                val c = RatClient(host, port, pw, "android-0.1")
                c.connect()
                client = c
                val session = DesktopSession(c, quality, false, object : DesktopSession.Listener {
                    override fun onFrame(s: DesktopSession) {
                        runOnUiThread {
                            deskView.setSnapshot(s.snapshot())
                            updateStatus()
                        }
                    }

                    override fun onPaused(s: DesktopSession, reason: String, msg: String) {
                        runOnUiThread { statusText.text = "已暂停：$msg" }
                    }

                    override fun onResumed(s: DesktopSession) {
                        runOnUiThread { statusText.text = "已恢复" }
                    }

                    override fun onEnded(s: DesktopSession, msg: String) {
                        runOnUiThread {
                            Toast.makeText(this@SessionActivity, "画面流结束：$msg", Toast.LENGTH_LONG).show()
                            disconnect()
                        }
                    }

                    override fun onError(s: DesktopSession, err: String) {
                        runOnUiThread {
                            Toast.makeText(this@SessionActivity, "连接出错：$err", Toast.LENGTH_LONG).show()
                            disconnect()
                        }
                    }
                })
                ds = session
                runOnUiThread {
                    deskView.session = session
                    statusText.text = "已连接 ${c.peerUser}@${c.peerHost}"
                    t0 = System.currentTimeMillis()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(this@SessionActivity,
                        "连接失败：${e.message}", Toast.LENGTH_LONG).show()
                    finish()
                }
            }
        }.start()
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
                text = label; textSize = 13f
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
                text = label; textSize = 13f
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
            rowMods.addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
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
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        scroll.addView(rowF)
        panel.addView(scroll)

        // 组合键
        val rowCombo = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun combo(label: String, vararg vks: Int) {
            rowCombo.addView(Button(this).apply {
                text = label; textSize = 13f
                setBackgroundColor(0xFF1B2233.toInt()); setTextColor(0xFFE9EDF5.toInt())
                setOnClickListener {
                    for (vk in vks) ds?.keyDown(vk)
                    for (vk in vks.reversed()) ds?.keyUp(vk)
                }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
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
            text = "释放全部按键"; textSize = 13f
            setBackgroundColor(0xFF2A1B22.toInt()); setTextColor(0xFFFFB4C0.toInt())
            setOnClickListener { releaseSticky(); ds?.releaseAll() }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        panel.addView(rowRel)

        return panel
    }

    private fun releaseSticky() {
        for (b in stickyMods.values) {
            b.tag = false
            b.setBackgroundColor(0xFF1B2233.toInt())
        }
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
