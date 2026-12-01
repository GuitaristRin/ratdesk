package ratdesk.android

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

/**
 * 崩溃详情页：把堆栈直接显示在手机屏幕上，用户截图/复制即可反馈。
 * 堆栈来源二选一：Intent 带入（刚崩溃），或私有目录里的 last_crash.txt（下次启动查看）。
 */
class CrashActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val traceExtra = intent.getStringExtra("trace")
        val device = intent.getStringExtra("device") ?: RatDeskApp.deviceLine()
        val trace = traceExtra
            ?: runCatching { RatDeskApp.crashFile(this).readText() }.getOrNull()
            ?: "（没有找到崩溃记录）"

        val pad = (14 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF0F1420.toInt())
            setPadding(pad, pad * 2, pad, pad)
        }

        root.addView(TextView(this).apply {
            text = "RatDesk 崩溃了"
            textSize = 20f
            setTextColor(0xFFFF6B6B.toInt())
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, pad)
        })
        root.addView(TextView(this).apply {
            text = "把下面这段发给我就能定位问题（点「复制」）"
            textSize = 12f
            setTextColor(0xFF7F8AA3.toInt())
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, pad)
        })
        root.addView(TextView(this).apply {
            text = device
            textSize = 12f
            setTextColor(0xFFC6D0E0.toInt())
            setPadding(0, 0, 0, pad / 2)
        })

        val body = TextView(this).apply {
            text = trace
            textSize = 10f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(0xFFE9EDF5.toInt())
            setTextIsSelectable(true)
        }
        val scroll = ScrollView(this)
        scroll.addView(body, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        row.addView(Button(this).apply {
            text = "复制"
            setOnClickListener {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("RatDesk 崩溃", "$device\n\n$trace"))
                Toast.makeText(this@CrashActivity, "已复制", Toast.LENGTH_SHORT).show()
            }
        })
        row.addView(Button(this).apply {
            text = "关闭"
            setOnClickListener {
                runCatching { RatDeskApp.crashFile(this@CrashActivity).delete() }
                finish()
            }
        })
        root.addView(row)

        setContentView(root)
    }
}
