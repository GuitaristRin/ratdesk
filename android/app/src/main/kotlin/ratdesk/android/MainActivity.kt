package ratdesk.android

import android.content.Context
import android.content.Intent
import android.hardware.input.InputManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.InputDevice
import android.view.ViewGroup
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 主机条目（SharedPreferences 持久化）。 */
class HostEntry(val host: String, val port: Int, val password: String,
                val quality: String, val lastUsed: Long)

object HostStore {
    private const val KEY = "hosts"

    fun load(ctx: Context): MutableList<HostEntry> {
        val sp = ctx.getSharedPreferences("ratdesk", Context.MODE_PRIVATE)
        val raw = sp.getString(KEY, null) ?: return mutableListOf()
        return try {
            val arr = Json.parseToJsonElement(raw) as? JsonArray ?: return mutableListOf()
            arr.mapNotNull { e ->
                (e as? JsonObject) ?: return@mapNotNull null
                fun s(k: String, d: String = "") = e[k]?.toString()?.trim('"')?.ifEmpty { d } ?: d
                HostEntry(s("host"), s("port", "47777").toIntOrNull() ?: 47777,
                          s("password"), s("quality", "auto"),
                          s("lastUsed", "0").toLongOrNull() ?: 0)
            }.toMutableList()
        } catch (_: Exception) {
            mutableListOf()
        }
    }

    fun save(ctx: Context, list: List<HostEntry>) {
        val arr = JsonArray(list.map {
            buildJsonObject {
                put("host", it.host); put("port", it.port); put("password", it.password)
                put("quality", it.quality); put("lastUsed", it.lastUsed)
            }
        })
        ctx.getSharedPreferences("ratdesk", Context.MODE_PRIVATE)
            .edit().putString(KEY, arr.toString()).apply()
    }

    fun upsert(ctx: Context, e: HostEntry) {
        val list = load(ctx)
        list.removeAll { it.host == e.host && it.port == e.port }
        list.add(0, e.copy2())
        if (list.size > 12) list.subList(12, list.size).clear()
        save(ctx, list)
    }

    private fun HostEntry.copy2() = HostEntry(host, port, password, quality, System.currentTimeMillis())
}

/** 连接页：IP + 端口 + 密码 + 画质 → 最近主机列表。 */
class MainActivity : AppCompatActivity() {

    private lateinit var editHost: EditText
    private lateinit var editPort: EditText
    private lateinit var editPw: EditText
    private lateinit var spinQuality: Spinner
    private lateinit var listLayout: LinearLayout
    private lateinit var peripheralStatus: TextView
    private var inputManager: InputManager? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val qualities = listOf("auto", "fluent", "hd", "eco")

    private val inputListener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) = refreshPeripherals()
        override fun onInputDeviceRemoved(deviceId: Int) = refreshPeripherals()
        override fun onInputDeviceChanged(deviceId: Int) = refreshPeripherals()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = ScrollView(this)
        root.setBackgroundColor(0xFF0F1420.toInt())
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(pad, pad * 2, pad, pad)
        root.addView(col, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        fun title(s: String) = TextView(this).apply {
            text = s; textSize = 20f; setTextColor(0xFFE9EDF5.toInt()); textAlignment = TextView.TEXT_ALIGNMENT_CENTER
            setPadding(0, pad, 0, pad * 2)
        }
        col.addView(title("RatDesk"))

        // 上次崩溃过？给个入口直接看堆栈（截图/复制即可反馈）
        runCatching {
            if (RatDeskApp.crashFile(this).exists()) {
                col.addView(TextView(this).apply {
                    text = "⚠ 上次启动崩溃过 —— 点此查看原因"
                    textSize = 14f
                    setTextColor(0xFFFF8A80.toInt())
                    gravity = Gravity.CENTER
                    setPadding(0, 0, 0, pad)
                    setOnClickListener {
                        startActivity(Intent(this@MainActivity, CrashActivity::class.java))
                    }
                })
            }
        }

        fun label(s: String) = TextView(this).apply {
            text = s; textSize = 13f; setTextColor(0xFF7F8AA3.toInt())
        }

        editHost = EditText(this).apply {
            hint = "被控端 IP（如 192.168.1.20）"; isSingleLine = true
        }
        editPort = EditText(this).apply {
            hint = "端口"; setText("47777"); isSingleLine = true
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        editPw = EditText(this).apply {
            hint = "连接密码"; isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val rowHost = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        rowHost.addView(editHost, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        rowHost.addView(editPort, LinearLayout.LayoutParams(
            (96 * resources.displayMetrics.density).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT))
        col.addView(label("被控端地址"))
        col.addView(rowHost)
        col.addView(label("密码"))
        col.addView(editPw)

        spinQuality = Spinner(this)
        spinQuality.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, qualities)
        val rowQ = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        rowQ.addView(label("画质"))
        rowQ.addView(spinQuality)
        col.addView(rowQ)

        val btn = Button(this).apply {
            text = "连接"; textSize = 16f
            setBackgroundColor(0xFF4E7CFF.toInt()); setTextColor(0xFFFFFFFF.toInt())
            setPadding(0, pad, 0, pad)
        }
        col.addView(btn)
        btn.setOnClickListener { doConnect() }

        peripheralStatus = TextView(this).apply {
            textSize = 13f
            setTextColor(0xFF7F8AA3.toInt())
            setPadding(0, pad, 0, 0)
        }
        col.addView(peripheralStatus)

        // 注意：addView() 返回 void（Kotlin 里是 Unit），不能在它后面链式取返回值。
        // 原写法 col.addView(label(...)).also { it as TextView } 会在运行时抛
        // ClassCastException: kotlin.Unit cannot be cast to TextView —— 启动即闪退。
        val recentLabel = label("最近连接（长按删除）")
        recentLabel.setPadding(0, pad * 2, 0, 0)
        col.addView(recentLabel)
        listLayout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(listLayout)

        setContentView(root)
        refreshList()
        inputManager = getSystemService(INPUT_SERVICE) as? InputManager
        refreshPeripherals()
        inputManager?.registerInputDeviceListener(inputListener, mainHandler)
    }

    override fun onResume() {
        super.onResume()
        refreshPeripherals()
    }

    override fun onDestroy() {
        try { inputManager?.unregisterInputDeviceListener(inputListener) } catch (_: Exception) {}
        super.onDestroy()
    }

    private fun refreshPeripherals() {
        if (!::peripheralStatus.isInitialized) return
        val im = inputManager ?: return
        val pads = ArrayList<String>()
        var mice = 0
        var kbs = 0
        for (id in im.inputDeviceIds) {
            val dev = im.getInputDevice(id) ?: continue
            if (dev.isVirtual) continue
            if (GamepadHandler.isGamepadDevice(dev)) {
                pads.add(dev.name ?: "Xbox 手柄")
            } else {
                val src = dev.sources
                val isMouse = (src and InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE ||
                    ((src and InputDevice.SOURCE_TOUCHPAD) == InputDevice.SOURCE_TOUCHPAD &&
                        (src and InputDevice.SOURCE_TOUCHSCREEN) != InputDevice.SOURCE_TOUCHSCREEN)
                if (isMouse) mice++
            }
            if (dev.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC) kbs++
        }
        val parts = ArrayList<String>()
        if (pads.isNotEmpty()) parts.add("手柄(${pads.joinToString(" / ")})")
        if (mice > 0) parts.add("鼠标/触控板")
        if (kbs > 0) parts.add("物理键盘")
        if (parts.isEmpty()) {
            peripheralStatus.text = "当前外设：未检测到外接键鼠或 Xbox 手柄"
            peripheralStatus.setTextColor(0xFF7F8AA3.toInt())
        } else {
            peripheralStatus.text = "已检测到外设：${parts.joinToString(" · ")}（连接后自动直通）"
            peripheralStatus.setTextColor(0xFF6AE3A5.toInt())
        }
    }

    private fun refreshList() {
        listLayout.removeAllViews()
        val hosts = HostStore.load(this)
        for (e in hosts) {
            val row = TextView(this).apply {
                text = "●  ${e.host}:${e.port}   ${e.quality}"
                textSize = 15f; setTextColor(0xFFC6D0E0.toInt())
                setPadding(0, (12 * resources.displayMetrics.density).toInt(), 0,
                           (12 * resources.displayMetrics.density).toInt())
                setOnClickListener {
                    editHost.setText(e.host); editPort.setText(e.port.toString())
                    editPw.setText(e.password)
                    spinQuality.setSelection(qualities.indexOf(e.quality).coerceAtLeast(0))
                    doConnect()
                }
                setOnLongClickListener {
                    val list = HostStore.load(this@MainActivity)
                    list.removeAll { it.host == e.host && it.port == e.port }
                    HostStore.save(this@MainActivity, list)
                    refreshList()
                    Toast.makeText(this@MainActivity, "已删除", Toast.LENGTH_SHORT).show()
                    true
                }
            }
            listLayout.addView(row)
        }
        if (hosts.isEmpty()) {
            listLayout.addView(TextView(this).apply {
                text = "（暂无）"; textSize = 13f; setTextColor(0xFF7F8AA3.toInt())
            })
        }
    }

    private fun doConnect() {
        val host = editHost.text.toString().trim()
        val port = editPort.text.toString().trim().toIntOrNull() ?: 47777
        val pw = editPw.text.toString()
        if (host.isEmpty() || pw.isEmpty()) {
            Toast.makeText(this, "请填写 IP 和密码", Toast.LENGTH_SHORT).show()
            return
        }
        val quality = qualities[spinQuality.selectedItemPosition.coerceIn(qualities.indices)]
        HostStore.upsert(this, HostEntry(host, port, pw, quality, 0))
        startActivity(Intent(this, SessionActivity::class.java).apply {
            putExtra("host", host); putExtra("port", port)
            putExtra("password", pw); putExtra("quality", quality)
        })
    }
}
