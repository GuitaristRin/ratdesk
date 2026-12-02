package ratdesk.android

import android.app.AlarmManager
import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.os.Process
import android.util.Log
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 应用入口：把未捕获异常变成"能看到的东西"。
 *
 * 目的：安卓端闪退时用户只能看到"应用停止运行"，开发者拿不到堆栈。
 * 这里在崩溃瞬间把堆栈写到私有目录，并用 AlarmManager 拉起 CrashActivity
 * （崩溃线程里直接 startActivity 往往来不及渲染），让用户能直接截图/复制。
 */
class RatDeskApp : Application() {

    companion object {
        private const val TAG = "RatDesk"
        const val CRASH_FILE = "last_crash.txt"

        fun crashFile(ctx: android.content.Context): File =
            File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, CRASH_FILE)

        fun deviceLine(): String =
            "%s %s · Android %s (SDK %d)".format(
                Build.MANUFACTURER, Build.MODEL,
                Build.VERSION.RELEASE, Build.VERSION.SDK_INT)
    }

    override fun onCreate() {
        super.onCreate()
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, err ->
            try {
                val sw = StringWriter()
                err.printStackTrace(PrintWriter(sw))
                val trace = sw.toString()
                Log.e(TAG, "崩溃: ${err.javaClass.simpleName}: ${err.message}", err)

                try {
                    crashFile(this).writeText(
                        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()) +
                            "\n" + deviceLine() + "\n\n" + trace)
                } catch (_: Throwable) {
                }

                // 崩溃线程不能可靠地直接起 Activity：交给系统闹钟 400ms 后拉起
                val i = Intent(this, CrashActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    putExtra("trace", trace)
                    putExtra("device", deviceLine())
                }
                val pi = PendingIntent.getActivity(
                    this, 1, i,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                val am = getSystemService(ALARM_SERVICE) as AlarmManager
                am.set(AlarmManager.RTC, System.currentTimeMillis() + 400, pi)
            } catch (_: Throwable) {
            }
            // 结束当前进程，让闹钟在新进程里把崩溃页拉起来
            Process.killProcess(Process.myPid())
            kotlin.system.exitProcess(10)
        }
    }
}
